//! Link ownership is independent of the selected UI slot. The GATT objects
//! live on one apartment thread. Only their numbers cross the thread boundary.
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

/// A late event from a retired worker must never match its replacement.
pub(super) fn next_link() -> u64 {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

#[derive(Default, Clone)]
pub(super) struct Active(Arc<Mutex<Vec<u64>>>);

impl Active {
    /// Several outstanding calls may detect the same stall.
    pub(super) fn retire(&self) -> Vec<u64> {
        std::mem::take(&mut *self.0.lock().unwrap())
    }
}

pub(super) struct Links<T> {
    entries: Vec<(u64, u64, T)>,
    active: Active,
}

impl<T> Links<T> {
    pub(super) fn new(active: Active) -> Self {
        Self { entries: Vec::new(), active }
    }

    pub(super) fn add(&mut self, id: u64, mac: u64, value: T) {
        self.entries.push((id, mac, value));
        self.active.0.lock().unwrap().push(id);
    }

    pub(super) fn get(&self, id: u64) -> Option<&T> {
        self.entries.iter().find(|e| e.0 == id).map(|e| &e.2)
    }

    pub(super) fn take(&mut self, id: u64) -> Option<T> {
        let index = self.entries.iter().position(|e| e.0 == id)?;
        self.active.0.lock().unwrap().retain(|&open| open != id);
        Some(self.entries.swap_remove(index).2)
    }

    pub(super) fn take_device(&mut self, mac: u64) -> Option<(u64, T)> {
        let id = self.entries.iter().find(|e| e.1 == mac)?.0;
        self.take(id).map(|value| (id, value))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn two_radios_and_a_delayed_close_use_distinct_links() {
        let mut links = Links::new(Active::default());
        let (a, b, replacement) = (next_link(), next_link(), next_link());
        links.add(a, 100, "A");
        links.add(b, 200, "B");
        assert_eq!(links.get(a), Some(&"A"));
        assert_eq!(links.get(b), Some(&"B"));
        assert_eq!(links.take_device(100), Some((a, "A")));
        links.add(replacement, 100, "new A");
        assert_eq!(links.get(a), None);
        assert_eq!(links.take(a), None);
        assert_eq!(links.get(replacement), Some(&"new A"));
        assert_eq!(links.take(b), Some("B"));
        assert_eq!(links.take_device(200), None);
    }

    #[test]
    fn retiring_a_worker_notifies_only_its_open_links_once() {
        let active = Active::default();
        let mut first = Links::new(active.clone());
        let (a, b) = (next_link(), next_link());
        first.add(a, 1, ());
        first.add(b, 2, ());
        first.take(a);
        let mut second = Links::new(Active::default());
        let c = next_link();
        second.add(c, 2, ());
        assert_eq!(active.retire(), vec![b]);
        assert!(active.retire().is_empty());
        assert_eq!(second.get(b), None);
        assert_eq!(second.get(c), Some(&()));
    }
}
