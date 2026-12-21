import Capacitor
import CoreBluetooth
import CoreLocation
import Foundation
import MeshcoreCore
import UIKit
import UserNotifications

/// The app's links to its radios, and one radio shared with a computer nearby
/// through the phone.
///
/// The page talks to each BLE radio through here, and each radio owns its own
/// radio core (`crates/meshcore-core`, `Radio`) with an isolated inbox SQLite
/// database. iOS suspends the page's scripts soon after the app leaves the
/// screen, while the `bluetooth-central` background mode keeps all connected
/// links up on one shared `CBCentralManager` and wakes this code for every
/// frame any radio sends. Its notices are drawn as the page's are
/// (`MeshWatch.show`), so the page's own notice for a chat takes the place of
/// the core's.
///
/// Shared with a computer, the phone serves the same UART service the radio
/// does (Nordic UART, `6E400001…`) for the radio currently chosen for sharing,
/// so a computer connects to the phone as if it were that radio and the core
/// takes turns between the two (`bluetooth-peripheral` keeps that side up too).
///
/// Both characteristics demand an encrypted link, so a computer has to be
/// paired with the phone first: iOS asks on its own screen.
///
/// A coverage survey runs in the chosen slot's core too, on the phone's
/// position read here, so it goes on with the phone locked or the app out of
/// sight (`surveyStart`).
final class MeshRelay: NSObject {
    static let shared = MeshRelay()

    private static let service = CBUUID(string: "6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    private static let rx = CBUUID(string: "6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    private static let tx = CBUUID(string: "6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    /// Where the inboxes were saved before the core kept a snapshot and a log of them.
    private static let inboxesKey = "meshnet.relay.inboxes"
    /// Where the core keeps the inboxes, in its database; left out of backups.
    private static let inboxesDir: URL = {
        var dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("relay", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? dir.setResourceValues(values)
        return dir
    }()
    private static let legacyDatabaseFile = inboxesDir.appendingPathComponent("inboxes.db")
    /// The inboxes' snapshot and log, as the core had them written before its database.
    private static let snapshotFile = inboxesDir.appendingPathComponent("inboxes.snapshot")
    private static let logFile = inboxesDir.appendingPathComponent("inboxes.log")
    /// Legacy single-radio notice settings and survey keys.
    private static let legacyWatchKey = "meshnet.relay.watch"
    private static let legacySurveyKey = "meshnet.relay.survey"

    /// One connected BLE radio slot with its own Rust core and SQLite inbox file.
    private final class RadioSlot {
        let id: UUID
        var name: String
        let core: Radio
        var radio: CBPeripheral?
        var radioRx: CBCharacteristic?
        var retry: DispatchWorkItem?
        var retryDelay = 1
        var writes: [Int64: () -> Void] = [:]
        var lastWrite: Int64 = 0
        var attached = false
        var up = false
        var surveyKept = 0

        var watchKey: String { "meshnet.relay.watch.\(id.uuidString)" }
        var surveyKey: String { "meshnet.relay.survey.\(id.uuidString)" }
        var advertName: String { String("Ommesh \(name)".prefix(20)) }

        init(id: UUID, name: String, core: Radio) {
            self.id = id
            self.name = name
            self.core = core
        }
    }

    /// Told of every change: `{ linked, on, computer, radio?, up?, deviceId?, radios }`.
    var onChange: (([String: Any]) -> Void)?
    /// Frames for the page, tagged with the radio UUID they came from.
    var onPageFrame: ((UUID, Data) -> Void)?
    /// The survey running moved on: what it is doing, and its last point, as the core's JSON.
    var onSurvey: ((String) -> Void)?

    private var slots: [UUID: RadioSlot] = [:]
    private var slotOrder: [UUID] = []
    /// Timers any slot's core is waiting on, and the background time that lets them fire out of sight.
    private var waiting = 0
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid
    private var inBackground = false

    private var server: CBPeripheralManager?
    private var central: CBCentralManager?
    private var served: CBMutableCharacteristic?
    private var published = false
    private var sharedSlotId: UUID?
    private var computer: CBCentral?
    /// Notifications iOS had no room for; sent when it says it is ready again.
    private var backlog: [Data] = []

    private var surveySlotId: UUID?
    /// Says where the phone is while a survey runs.
    private var locator: CLLocationManager?

    var isOn: Bool { !slots.isEmpty }
    var isSharing: Bool { sharedSlotId != nil && slots[sharedSlotId!] != nil }
    var isSurveying: Bool { surveySlotId != nil && slots[surveySlotId!] != nil }

    override init() {
        super.init()
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(wentToBackground), name: UIApplication.didEnterBackgroundNotification, object: nil)
        center.addObserver(self, selector: #selector(cameToFront), name: UIApplication.willEnterForegroundNotification, object: nil)
        // A survey the app stopped under is still on the locked screen, with nothing behind it.
        SurveyGlance.end()
    }

    // MARK: slot resolution & per-radio inboxes

    private func resolveSlot(_ id: UUID?) -> RadioSlot? {
        // An explicit id can outlive its link. Only legacy calls omit the id.
        if let id { return slots[id] }
        if let first = slotOrder.first, let slot = slots[first] { return slot }
        return nil
    }

    private static func databaseFile(for id: UUID) -> URL {
        inboxesDir.appendingPathComponent("inboxes_\(id.uuidString.lowercased()).db")
    }

    /// Loads an isolated Rust `Radio` core for `id`, migrating the legacy single-radio
    /// `inboxes.db` (or earlier snapshot/log) into the first slot created after upgrade.
    private static func loadCore(for id: UUID) -> Radio {
        let files = FileManager.default
        let targetDb = databaseFile(for: id)
        if !files.fileExists(atPath: targetDb.path), files.fileExists(atPath: legacyDatabaseFile.path) {
            try? files.moveItem(at: legacyDatabaseFile, to: targetDb)
            for suffix in ["-wal", "-shm"] {
                let oldSide = URL(fileURLWithPath: legacyDatabaseFile.path + suffix)
                let newSide = URL(fileURLWithPath: targetDb.path + suffix)
                if files.fileExists(atPath: oldSide.path) { try? files.moveItem(at: oldSide, to: newSide) }
            }
        }
        var snapshot = Data()
        var log = Data()
        var read = true
        if !files.fileExists(atPath: targetDb.path) {
            do {
                if files.fileExists(atPath: snapshotFile.path) { snapshot = try Data(contentsOf: snapshotFile) }
                if files.fileExists(atPath: logFile.path) { log = try Data(contentsOf: logFile) }
            } catch {
                read = false
                NSLog("MeshRelay: the saved inboxes could not be read: %@", error.localizedDescription)
            }
        }
        let saved = UserDefaults.standard.dictionary(forKey: inboxesKey) as? [String: [Data]] ?? [:]
        var inboxes: [Inbox] = []
        if !files.fileExists(atPath: targetDb.path) {
            for (name, frames) in saved {
                if let client = MeshRelay.client(named: name) { inboxes.append(Inbox(client: client, frames: frames)) }
            }
        }
        let radio = Radio(database: targetDb.path, snapshot: snapshot, log: log, inboxes: inboxes)
        if radio.onDisk() && read {
            try? files.removeItem(at: snapshotFile)
            try? files.removeItem(at: logFile)
            UserDefaults.standard.removeObject(forKey: inboxesKey)
        }
        return radio
    }

    /// A client's inbox as it was saved before the core: `page` and `computer`.
    private static func client(named name: String) -> Client? {
        switch name {
        case "page": return .page
        case "computer": return .computer
        default: return nil
        }
    }

    private func notificationTag(for slot: RadioSlot, tag: String) -> String {
        "r:\(slot.id.uuidString)|\(tag)"
    }

    // Same UTF-16 FNV-1a as noticeId() in the page, including for a single radio.
    private func notificationIdentifier(_ tag: String) -> Int {
        var hash: UInt32 = 2166136261
        for unit in tag.utf16 {
            hash ^= UInt32(unit)
            hash = hash &* 16777619
        }
        let id = hash & 0x7fffffff
        return Int(id == 0 ? 1 : id)
    }

    // Also remove notices still in Notification Center from older releases.
    private func legacyNotificationIdentifier(for slot: RadioSlot, baseId: Int) -> Int {
        var hash: UInt32 = 2166136261
        for byte in slot.id.uuidString.utf8 {
            hash ^= UInt32(byte)
            hash = hash &* 16777619
        }
        let mixed = (UInt32(bitPattern: Int32(truncatingIfNeeded: baseId)) ^ hash) & 0x7fffffff
        return Int(mixed == 0 ? 1 : mixed)
    }

    // MARK: the core asks; this does

    private func run(_ effects: [Effect], for slot: RadioSlot) {
        for effect in effects {
            switch effect {
            case let .toRadio(frame):
                writeRadio(frame, to: slot)
            case let .toClient(client, frame):
                if client == .computer {
                    if sharedSlotId == slot.id { toComputer(frame) }
                } else {
                    onPageFrame?(slot.id, frame)
                }
            case let .written(write):
                slot.writes.removeValue(forKey: write)?()
            case let .wait(timer, millis):
                wait(timer, millis: millis, for: slot)
            case let .post(notice):
                // A burst of news rings with its first notice only.
                let sound = notice.silent ? nil : notice.sound
                let title = (slots.count > 1 && !slot.name.isEmpty) ? "\(slot.name) · \(notice.title)" : notice.title
                let tag = notificationTag(for: slot, tag: notice.tag)
                let id = notificationIdentifier(tag)
                let shown = PageNotice(id: id, tag: tag, title: title, body: notice.body, sound: sound, quiet: notice.quiet)
                MeshWatch.show(shown) { error in
                    if let error { NSLog("MeshRelay: a notice was not shown: %@", error.localizedDescription) }
                }
            case let .withdraw(tag, id):
                let center = UNUserNotificationCenter.current()
                let current = notificationIdentifier(notificationTag(for: slot, tag: tag))
                let legacy = legacyNotificationIdentifier(for: slot, baseId: Int(id))
                let ids = [String(current), String(id), String(legacy)]
                center.removePendingNotificationRequests(withIdentifiers: ids)
                center.removeDeliveredNotifications(withIdentifiers: ids)
            case .surveyChanged:
                if surveySlotId == slot.id { surveyChanged(for: slot) }
            case let .log(line):
                NSLog("MeshRelay[%@]: %@", slot.name, line)
            }
        }
    }

    /// A timer for the core. Out of sight, iOS lets the app run a little after each frame from the
    /// radio; background time covers the rest, so a notice is not left waiting for the next frame.
    private func wait(_ timer: MeshcoreCore.Timer, millis: Int64, for slot: RadioSlot) {
        waiting += 1
        if backgroundTask == .invalid, UIApplication.shared.applicationState == .background {
            backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "radio core") { [weak self] in self?.endBackgroundTask() }
        }
        let slotId = slot.id
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(Int(millis))) { [weak self] in
            guard let self else { return }
            if let live = self.slots[slotId], live === slot {
                self.run(live.core.timeout(timer: timer, now: Int64(Date().timeIntervalSince1970 * 1000)), for: live)
            }
            self.waiting -= 1
            if self.waiting == 0 { self.endBackgroundTask() }
        }
    }

    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }

    @objc private func wentToBackground() {
        inBackground = true
        for slot in slots.values {
            run(slot.core.setBackground(background: true), for: slot)
        }
    }

    @objc private func cameToFront() {
        inBackground = false
        for slot in slots.values {
            run(slot.core.setBackground(background: false), for: slot)
        }
    }

    // MARK: the link

    /// Links to a radio the page is connected to (the BLE plugin's id), keeping any
    /// other already-linked radios alive. Shares this radio with a computer if `share`
    /// and no other slot currently owns sharing.
    func start(radio id: UUID, name: String, share: Bool) {
        let slot: RadioSlot
        if let existing = slots[id] {
            existing.name = name
            slot = existing
        } else {
            let core = MeshRelay.loadCore(for: id)
            slot = RadioSlot(id: id, name: name, core: core)
            slots[id] = slot
            slotOrder.append(id)
            if let watch = UserDefaults.standard.string(forKey: slot.watchKey) ?? UserDefaults.standard.string(forKey: MeshRelay.legacyWatchKey) {
                run(core.configure(json: watch), for: slot)
            }
            if inBackground {
                run(core.setBackground(background: true), for: slot)
            }
        }
        if central == nil {
            central = CBCentralManager(delegate: self, queue: nil, options: [CBCentralManagerOptionShowPowerAlertKey: false])
        } else {
            attachRadio(slot)
        }
        if share && (sharedSlotId == nil || sharedSlotId == id) {
            self.share(true, radio: id)
        } else {
            changed(for: id)
        }
    }

    /// Shares the specified (or primary) radio with a computer, or stops sharing it.
    func share(_ on: Bool, radio id: UUID? = nil) {
        guard let target = resolveSlot(id) else {
            guard id == nil else { return }
            sharedSlotId = nil
            unpublish()
            changed(for: id)
            return
        }
        if on {
            if let previousId = sharedSlotId, previousId != target.id {
                unpublish()
            }
            sharedSlotId = target.id
            if server == nil {
                server = CBPeripheralManager(delegate: self, queue: nil, options: [CBPeripheralManagerOptionShowPowerAlertKey: false])
            } else {
                publish()
            }
        } else if sharedSlotId == target.id || id == nil {
            sharedSlotId = nil
            unpublish()
        }
        changed(for: target.id)
    }

    /// Lets go of one radio (when `id` is given) or all radios (when `id` is nil).
    func stop(radio id: UUID? = nil) {
        if let id {
            // Finish while the survey's own core is still available.
            if surveySlotId == id { _ = surveyStop(radio: id, keepPoints: true) }
            guard let slot = slots.removeValue(forKey: id) else {
                changed(for: id, linkedOverride: false)
                return
            }
            slotOrder.removeAll { $0 == id }
            if sharedSlotId == id {
                sharedSlotId = nil
                unpublish()
            }
            if slot.attached {
                slot.attached = false
                run(slot.core.detach(client: .page), for: slot)
            }
            releaseRadio(slot)
            changed(for: id, linkedOverride: false)
            return
        }
        // Stop every slot.
        let ids = slotOrder
        sharedSlotId = nil
        unpublish()
        if let sId = surveySlotId { _ = surveyStop(radio: sId, keepPoints: true) }
        for slotId in ids {
            guard let slot = slots.removeValue(forKey: slotId) else { continue }
            if slot.attached {
                slot.attached = false
                run(slot.core.detach(client: .page), for: slot)
            }
            releaseRadio(slot)
        }
        slotOrder.removeAll()
        changed(for: nil, linkedOverride: false)
    }

    func state(for id: UUID? = nil, linkedOverride: Bool? = nil) -> [String: Any] {
        let focused = resolveSlot(id)
        let list: [[String: Any]] = slotOrder.compactMap { slotId in
            guard let s = slots[slotId] else { return nil }
            return [
                "deviceId": s.id.uuidString,
                "name": s.name,
                "up": s.up,
                "shared": sharedSlotId == s.id,
            ]
        }
        var payload: [String: Any] = [
            "linked": linkedOverride ?? (id != nil ? slots[id!] != nil : !slots.isEmpty),
            "on": isSharing,
            "computer": computer != nil,
            "radios": list,
        ]
        if let id {
            payload["deviceId"] = id.uuidString
            payload["radio"] = id.uuidString
            payload["up"] = slots[id]?.up ?? false
        } else if let focused {
            payload["radio"] = focused.id.uuidString
            payload["up"] = focused.up
        }
        if let sharedId = sharedSlotId {
            payload["sharedDeviceId"] = sharedId.uuidString
        }
        return payload
    }

    var state: [String: Any] { state(for: nil) }

    private func changed(for id: UUID? = nil, linkedOverride: Bool? = nil) {
        onChange?(state(for: id, linkedOverride: linkedOverride))
    }

    // MARK: the page

    func attachPage(radio id: UUID? = nil) {
        guard let slot = resolveSlot(id) else { return }
        slot.attached = true
        run(slot.core.attach(client: .page), for: slot)
    }

    func detachPage(radio id: UUID? = nil) {
        guard let slot = resolveSlot(id) else { return }
        slot.attached = false
        run(slot.core.detach(client: .page), for: slot)
    }

    /// `dispatched` is called once the frame has gone to the radio, or been answered here.
    func fromPage(_ frame: Data, radio id: UUID? = nil, dispatched: @escaping () -> Void) {
        guard let slot = resolveSlot(id) else {
            dispatched()
            return
        }
        slot.lastWrite += 1
        slot.writes[slot.lastWrite] = dispatched
        run(slot.core.fromClient(client: .page, frame: frame, write: slot.lastWrite), for: slot)
    }

    /// The page's notice settings, sounds included, and names, as the JSON the core reads
    /// (`WatchConfig`); kept per radio, for a start without the page.
    func configure(json: String, radio id: UUID? = nil) {
        if let id {
            guard let slot = slots[id] else { return }
            UserDefaults.standard.set(json, forKey: slot.watchKey)
            run(slot.core.configure(json: json), for: slot)
            return
        }
        UserDefaults.standard.set(json, forKey: MeshRelay.legacyWatchKey)
        if let slot = resolveSlot(nil) {
            UserDefaults.standard.set(json, forKey: slot.watchKey)
            run(slot.core.configure(json: json), for: slot)
        }
    }

    /// The page announced this tag itself.
    func announced(_ tag: String, radio id: UUID? = nil) {
        if let id {
            guard let slot = slots[id] else { return }
            run(slot.core.announced(tag: tag), for: slot)
            return
        }
        for slot in slots.values {
            run(slot.core.announced(tag: tag), for: slot)
        }
    }

    // MARK: the coverage survey

    /// The phone's clock, ms, which is the core's for a survey.
    private static func now() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000)
    }

    /// Starts the coverage survey the page describes (`survey.rs` reads the JSON) on the given slot.
    func surveyStart(json: String, radio id: UUID? = nil) -> String? {
        guard let slot = resolveSlot(id) else { return nil }
        if let prevId = surveySlotId, prevId != slot.id {
            _ = surveyStop(radio: prevId, keepPoints: true)
        }
        UserDefaults.standard.removeObject(forKey: slot.surveyKey)
        UserDefaults.standard.removeObject(forKey: MeshRelay.legacySurveyKey)
        slot.surveyKept = 0
        run(slot.core.surveyStart(json: json, now: MeshRelay.now()), for: slot)
        guard let now = slot.core.survey(full: true) else { return nil }
        surveySlotId = slot.id
        followPhone()
        SurveyGlance.show(status: now)
        return now
    }

    /// Ends the survey. Returns it as it ended, or the one the app stopped under, which is then kept no more.
    func surveyStop(radio id: UUID? = nil, keepPoints: Bool = false) -> String? {
        let targetId = id ?? surveySlotId
        let slot = resolveSlot(targetId)
        if targetId != nil && slot == nil { return nil }
        let last = survey(radio: targetId)
        if surveySlotId == nil || surveySlotId == targetId {
            surveySlotId = nil
            locator?.stopUpdatingLocation()
            SurveyGlance.end()
        }
        if let slot {
            run(slot.core.surveyStop(), for: slot)
            if keepPoints, let last {
                UserDefaults.standard.set(last, forKey: slot.surveyKey)
            } else {
                UserDefaults.standard.removeObject(forKey: slot.surveyKey)
            }
        }
        UserDefaults.standard.removeObject(forKey: MeshRelay.legacySurveyKey)
        return last
    }

    /// The survey running, points and all; with none running, the one the app stopped under, if its points were kept.
    func survey(radio id: UUID? = nil) -> String? {
        if let slot = resolveSlot(id ?? surveySlotId) {
            return slot.core.survey(full: true)
                ?? UserDefaults.standard.string(forKey: slot.surveyKey)
                ?? UserDefaults.standard.string(forKey: MeshRelay.legacySurveyKey)
        }
        return id == nil ? UserDefaults.standard.string(forKey: MeshRelay.legacySurveyKey) : nil
    }

    func surveyRunning(radio id: UUID?) -> Bool {
        isSurveying && (id == nil || surveySlotId == id)
    }

    /// The page hears how the survey moved on, the locked screen shows it, and a new point is kept for a page that comes later.
    private func surveyChanged(for slot: RadioSlot) {
        guard let now = slot.core.survey(full: false) else { return }
        if isSurveying { SurveyGlance.show(status: now) }
        if let data = now.data(using: .utf8),
           let status = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let count = status["count"] as? Int, count != slot.surveyKept {
            slot.surveyKept = count
            UserDefaults.standard.set(slot.core.survey(full: true), forKey: slot.surveyKey)
        }
        // A page out of sight reads the whole survey when it is back.
        if UIApplication.shared.applicationState != .background { onSurvey?(now) }
    }

    private func followPhone() {
        let locator = self.locator ?? CLLocationManager()
        self.locator = locator
        locator.delegate = self
        locator.desiredAccuracy = kCLLocationAccuracyBest
        locator.distanceFilter = kCLDistanceFilterNone
        locator.activityType = .otherNavigation
        locator.pausesLocationUpdatesAutomatically = false
        locator.allowsBackgroundLocationUpdates = true
        locator.showsBackgroundLocationIndicator = true
        locator.startUpdatingLocation()
    }

    // MARK: the computer's side

    private var sharedSlot: RadioSlot? {
        sharedSlotId.flatMap { slots[$0] }
    }

    private func publish() {
        guard let server, server.state == .poweredOn, isSharing else { return }
        if published {
            advertise()
            return
        }
        let rx = CBMutableCharacteristic(type: MeshRelay.rx, properties: [.write, .writeWithoutResponse], value: nil, permissions: [.writeEncryptionRequired])
        let tx = CBMutableCharacteristic(type: MeshRelay.tx, properties: [.notifyEncryptionRequired], value: nil, permissions: [.readEncryptionRequired])
        let service = CBMutableService(type: MeshRelay.service, primary: true)
        service.characteristics = [rx, tx]
        served = tx
        published = true
        server.add(service)
    }

    private func unpublish() {
        server?.stopAdvertising()
        server?.removeAllServices()
        published = false
        served = nil
        dropComputer()
    }

    /// Only while no computer is connected: this serves one, as the firmware does.
    private func advertise() {
        guard let server, server.state == .poweredOn, let slot = sharedSlot, computer == nil, !server.isAdvertising else { return }
        server.startAdvertising([
            CBAdvertisementDataLocalNameKey: slot.advertName,
            CBAdvertisementDataServiceUUIDsKey: [MeshRelay.service],
        ])
    }

    private func dropComputer() {
        guard computer != nil else { return }
        computer = nil
        backlog = []
        if let slot = sharedSlot {
            run(slot.core.detach(client: .computer), for: slot)
        }
    }

    private func toComputer(_ frame: Data) {
        guard computer != nil else { return }
        if !backlog.isEmpty {
            backlog.append(frame)
            return
        }
        send(frame)
    }

    /// False when iOS's queue is full; the frame then waits in the backlog.
    @discardableResult
    private func send(_ frame: Data) -> Bool {
        guard let server, let served, let computer else { return true }
        if frame.count > computer.maximumUpdateValueLength {
            NSLog("MeshRelay: a %d-byte frame does not fit the computer's %d", frame.count, computer.maximumUpdateValueLength)
        }
        if server.updateValue(frame, for: served, onSubscribedCentrals: [computer]) { return true }
        backlog.insert(frame, at: 0)
        return false
    }

    // MARK: the radio's side

    private func attachRadio(_ slot: RadioSlot) {
        slot.retry?.cancel()
        slot.retry = nil
        guard let central, central.state == .poweredOn else { return }
        if let radio = slot.radio, radio.state == .connected || radio.state == .connecting { return }
        let peripheral = central.retrieveConnectedPeripherals(withServices: [MeshRelay.service]).first { $0.identifier == slot.id }
            ?? central.retrievePeripherals(withIdentifiers: [slot.id]).first
        guard let peripheral else {
            retryRadio(slot)
            return
        }
        slot.radio = peripheral
        slot.radioRx = nil
        slot.up = false
        peripheral.delegate = self
        // To a radio the system is already connected to this answers at once;
        // to one out of range it waits, which is what a link that is on wants.
        central.connect(peripheral, options: nil)
    }

    // A failed request is no longer pending in CoreBluetooth. Keep at most one
    // retry per live slot. A powered-off adapter resumes through its state callback.
    private func retryRadio(_ slot: RadioSlot) {
        guard slots[slot.id] === slot, slot.retry == nil, central?.state == .poweredOn else { return }
        let delay = slot.retryDelay
        slot.retryDelay = min(delay * 2, 30)
        let retry = DispatchWorkItem { [weak self, weak slot] in
            guard let self, let slot, self.slots[slot.id] === slot else { return }
            slot.retry = nil
            self.attachRadio(slot)
        }
        slot.retry = retry
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(delay), execute: retry)
    }

    private func releaseRadio(_ slot: RadioSlot) {
        slot.retry?.cancel()
        slot.retry = nil
        slot.up = false
        run(slot.core.radioDown(), for: slot)
        guard let radio = slot.radio else { return }
        slot.radio = nil
        slot.radioRx = nil
        central?.cancelPeripheralConnection(radio)
    }

    /// Only called while the radio is up: the core holds commands until then.
    private func writeRadio(_ frame: Data, to slot: RadioSlot) {
        guard let radio = slot.radio, let radioRx = slot.radioRx, radio.state == .connected else {
            NSLog("MeshRelay[%@]: a frame for the radio with no radio", slot.name)
            return
        }
        // With response, as the page writes: the characteristic demands encryption.
        radio.writeValue(frame, for: radioRx, type: .withResponse)
    }

    private func slot(for peripheral: CBPeripheral) -> RadioSlot? {
        slots[peripheral.identifier] ?? slots.values.first { $0.radio === peripheral }
    }
}

extension MeshRelay: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        if peripheral.state == .poweredOn {
            publish()
        } else {
            // A Bluetooth restart takes the published service with it.
            published = false
            served = nil
            if computer != nil {
                dropComputer()
                changed()
            }
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error {
            NSLog("MeshRelay: the service was not published: %@", error.localizedDescription)
            published = false
            return
        }
        advertise()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        guard characteristic.uuid == MeshRelay.tx, isSharing else { return }
        take(computer: central, peripheral)
    }

    /// The computer the radio is shared with from now on: the core keeps its messages and answers it.
    private func take(computer central: CBCentral, _ peripheral: CBPeripheralManager) {
        guard let slot = sharedSlot else { return }
        computer = central
        backlog = []
        peripheral.stopAdvertising()
        peripheral.setDesiredConnectionLatency(.low, for: central)
        run(slot.core.attach(client: .computer), for: slot)
        attachRadio(slot)
        changed(for: slot.id)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic) {
        guard characteristic.uuid == MeshRelay.tx, central.identifier == computer?.identifier else { return }
        dropComputer()
        advertise()
        changed()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        guard let first = requests.first, let slot = sharedSlot else {
            if let first = requests.first { peripheral.respond(to: first, withResult: .unlikelyError) }
            return
        }
        if computer == nil, isSharing, served?.subscribedCentrals?.contains(where: { $0.identifier == first.central.identifier }) == true {
            take(computer: first.central, peripheral)
        }
        guard computer?.identifier == first.central.identifier else {
            peripheral.respond(to: first, withResult: .unlikelyError)
            return
        }
        var frame = Data()
        for request in requests where request.characteristic.uuid == MeshRelay.rx {
            if let value = request.value { frame.append(value) }
        }
        peripheral.respond(to: first, withResult: .success)
        if !frame.isEmpty { run(slot.core.fromClient(client: .computer, frame: frame, write: nil), for: slot) }
    }

    func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) {
        while !backlog.isEmpty {
            let frame = backlog.removeFirst()
            if !send(frame) { return }
        }
    }
}

extension MeshRelay: CLLocationManagerDelegate {
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let sId = surveySlotId, let slot = slots[sId], let fix = locations.last, fix.horizontalAccuracy >= 0 else { return }
        run(slot.core.surveyFix(
            lat: fix.coordinate.latitude,
            lon: fix.coordinate.longitude,
            accuracy: fix.horizontalAccuracy,
            at: Int64(fix.timestamp.timeIntervalSince1970 * 1000),
            now: MeshRelay.now()
        ), for: slot)
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        NSLog("MeshRelay: the phone's position did not come: %@", error.localizedDescription)
    }
}

extension MeshRelay: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn {
            for slot in slots.values { attachRadio(slot) }
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard let slot = slot(for: peripheral), slot.radio === peripheral else { return }
        slot.retryDelay = 1
        peripheral.discoverServices([MeshRelay.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard let slot = slot(for: peripheral), slot.radio === peripheral else { return }
        slot.radio = nil
        slot.radioRx = nil
        slot.up = false
        run(slot.core.radioDown(), for: slot)
        changed(for: slot.id)
        retryRadio(slot)
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard let slot = slot(for: peripheral), slot.radio === peripheral else { return }
        slot.radioRx = nil
        slot.up = false
        run(slot.core.radioDown(), for: slot)
        changed(for: slot.id)
        // Asked again: iOS keeps the request and connects when the radio is back, the app asleep or not.
        if slots[slot.id] === slot && central.state == .poweredOn { central.connect(peripheral, options: nil) }
    }
}

extension MeshRelay: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        for service in peripheral.services ?? [] where service.uuid == MeshRelay.service {
            peripheral.discoverCharacteristics([MeshRelay.rx, MeshRelay.tx], for: service)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let slot = slot(for: peripheral) else { return }
        for characteristic in service.characteristics ?? [] {
            if characteristic.uuid == MeshRelay.rx {
                slot.radioRx = characteristic
            } else if characteristic.uuid == MeshRelay.tx {
                peripheral.setNotifyValue(true, for: characteristic)
            }
        }
    }

    /// The radio is up once its TX notifies here: then the waiting commands go.
    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard let slot = slot(for: peripheral), characteristic.uuid == MeshRelay.tx else { return }
        if let error {
            NSLog("MeshRelay[%@]: the radio's TX did not subscribe: %@", slot.name, error.localizedDescription)
            return
        }
        if characteristic.isNotifying, slot.radioRx != nil {
            slot.up = true
            run(slot.core.radioUp(), for: slot)
            changed(for: slot.id)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, let slot = slot(for: peripheral), characteristic.uuid == MeshRelay.tx, let value = characteristic.value, !value.isEmpty else { return }
        run(slot.core.fromRadio(frame: value), for: slot)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error { NSLog("MeshRelay: a write to the radio failed: %@", error.localizedDescription) }
    }
}

/// The page's side of its links to one or more BLE radios. Every method accepts an
/// optional `deviceId` (defaulting to the primary slot for single-radio callers).
@objc(MeshRelayPlugin)
final class MeshRelayPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "MeshRelayPlugin"
    let jsName = "MeshRelay"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "start", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "share", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "stop", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "state", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "attach", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "detach", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "send", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "configure", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "announced", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "surveyStart", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "surveyStop", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "survey", returnType: CAPPluginReturnPromise),
    ]

    override func load() {
        MeshRelay.shared.onChange = { [weak self] state in
            self?.notifyListeners("state", data: state)
        }
        MeshRelay.shared.onPageFrame = { [weak self] id, frame in
            self?.notifyListeners("frame", data: ["deviceId": id.uuidString, "data": frame.base64EncodedString()])
        }
        MeshRelay.shared.onSurvey = { [weak self] json in
            self?.notifyListeners("survey", data: ["json": json])
        }
    }

    private static func answer(_ json: String?, running: Bool) -> [String: Any] {
        ["json": json as Any? ?? NSNull(), "running": running]
    }

    private static func deviceId(_ call: CAPPluginCall) -> UUID? {
        call.getString("deviceId").flatMap { UUID(uuidString: $0) }
    }

    // Missing means the old single-radio API. An invalid id must never select the first radio.
    private static func withDevice(_ call: CAPPluginCall, _ action: @escaping (UUID?) -> Void) {
        let id = deviceId(call)
        if call.getString("deviceId") != nil && id == nil {
            call.reject("invalid radio deviceId")
            return
        }
        DispatchQueue.main.async { action(id) }
    }

    @objc func surveyStart(_ call: CAPPluginCall) {
        guard let json = call.getString("json") else {
            call.reject("surveyStart needs json")
            return
        }
        MeshRelayPlugin.withDevice(call) { id in
            let now = MeshRelay.shared.surveyStart(json: json, radio: id)
            call.resolve(MeshRelayPlugin.answer(now, running: MeshRelay.shared.surveyRunning(radio: id)))
        }
    }

    @objc func surveyStop(_ call: CAPPluginCall) {
        MeshRelayPlugin.withDevice(call) { id in
            call.resolve(MeshRelayPlugin.answer(MeshRelay.shared.surveyStop(radio: id), running: MeshRelay.shared.surveyRunning(radio: id)))
        }
    }

    @objc func survey(_ call: CAPPluginCall) {
        MeshRelayPlugin.withDevice(call) { id in
            call.resolve(MeshRelayPlugin.answer(MeshRelay.shared.survey(radio: id), running: MeshRelay.shared.surveyRunning(radio: id)))
        }
    }

    @objc func start(_ call: CAPPluginCall) {
        guard let id = MeshRelayPlugin.deviceId(call) else {
            call.reject("start needs the radio's deviceId")
            return
        }
        let name = call.getString("name") ?? ""
        let share = call.getBool("share") ?? false
        DispatchQueue.main.async {
            MeshRelay.shared.start(radio: id, name: name, share: share)
            call.resolve(MeshRelay.shared.state(for: id))
        }
    }

    @objc func share(_ call: CAPPluginCall) {
        let on = call.getBool("on") ?? false
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.share(on, radio: id)
            call.resolve(MeshRelay.shared.state(for: id))
        }
    }

    @objc func stop(_ call: CAPPluginCall) {
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.stop(radio: id)
            call.resolve(MeshRelay.shared.state(for: id))
        }
    }

    @objc func state(_ call: CAPPluginCall) {
        MeshRelayPlugin.withDevice(call) { id in
            call.resolve(MeshRelay.shared.state(for: id))
        }
    }

    @objc func attach(_ call: CAPPluginCall) {
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.attachPage(radio: id)
            call.resolve()
        }
    }

    @objc func detach(_ call: CAPPluginCall) {
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.detachPage(radio: id)
            call.resolve()
        }
    }

    @objc func send(_ call: CAPPluginCall) {
        guard let data = call.getString("data").flatMap({ Data(base64Encoded: $0) }) else {
            call.reject("send needs base64 data")
            return
        }
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.fromPage(data, radio: id) { call.resolve() }
        }
    }

    @objc func configure(_ call: CAPPluginCall) {
        guard let json = call.getString("json") else {
            call.reject("configure needs json")
            return
        }
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.configure(json: json, radio: id)
            call.resolve()
        }
    }

    @objc func announced(_ call: CAPPluginCall) {
        let tag = call.getString("tag") ?? ""
        MeshRelayPlugin.withDevice(call) { id in
            MeshRelay.shared.announced(tag, radio: id)
            call.resolve()
        }
    }
}
