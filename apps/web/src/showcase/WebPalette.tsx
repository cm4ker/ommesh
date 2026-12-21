import { useState, type ReactNode } from "react";
import { AdvType } from "@meshnet/meshcore";
import { Avatar, SenderName } from "../components/Avatar.js";
import { SignalBars } from "../components/connect/parts.js";
import {
  AirIcon,
  AlertIcon,
  AttachIcon,
  BellIcon,
  BluetoothIcon,
  CheckIcon,
  CopyIcon,
  DoubleCheckIcon,
  HeartFilledIcon,
  InfoIcon,
  MoonIcon,
  MoreIcon,
  PaletteIcon,
  PinIcon,
  PlusIcon,
  RadioIcon,
  RefreshIcon,
  ReplyIcon,
  SendIcon,
  ShieldIcon,
  SlidersIcon,
  StarFilledIcon,
  TrashIcon,
  UsbIcon,
  WavesIcon,
  WifiIcon,
} from "../components/Icons.js";
import { marked } from "../components/Marked.js";
import { Sparkline } from "../components/node/Sparkline.js";
import { NoticeCard, NoticeReply } from "../components/NoticeCard.js";
import { t } from "../i18n/index.js";
import { toast } from "../lib/toast.js";
import {
  bubbleVariable,
  cssVariable,
  sharedTokens,
  themes,
  type BubbleToken,
  type SharedToken,
  type Theme,
  type ThemeToken,
} from "../theme/themes.js";
import { Button, IconButton } from "../ui/Button.js";
import { Confirm, Dialog, Prompt } from "../ui/Dialog.js";
import { Field, Input, PasswordInput, Row, SearchField, Section, Select, Toggle } from "../ui/Field.js";
import { ActionRow, AirMark, Block, ChoiceRow, Group, InfoRow, LinkRow, SelectRow, StepperRow, SwitchRow } from "../ui/List.js";
import { showMenu } from "../ui/Menu.js";
import { Sheet } from "../ui/Sheet.js";
import { MarkedSlider, type SliderMark } from "../ui/Slider.js";
import { ICON_CATALOG } from "./iconCatalog.js";

const THEME_TOKEN_LIST: ThemeToken[] = [
  "bg",
  "panel",
  "chrome",
  "elevated",
  "hover",
  "selected",
  "border",
  "borderStrong",
  "text",
  "textMuted",
  "textFaint",
  "accent",
  "accentContrast",
  "danger",
  "warning",
  "success",
  "bubbleOut",
  "bubbleIn",
];

const COMPUTED_TOKENS = [
  { name: "--accent-subtle", css: "var(--accent-subtle)" },
  { name: "--danger-subtle", css: "var(--danger-subtle)" },
  { name: "--warning-subtle", css: "var(--warning-subtle)" },
  { name: "--success-subtle", css: "var(--success-subtle)" },
  { name: "--bubble-bad", css: "var(--bubble-bad)" },
];

const BUBBLE_TOKEN_LIST: BubbleToken[] = ["text", "textMuted", "textFaint", "accent", "danger", "warning"];
const SHARED_TOKEN_LIST: SharedToken[] = [
  "toastBg",
  "toastBorder",
  "toastText",
  "toastMuted",
  "toastAccent",
  "toastErrorBg",
  "toastErrorBorder",
  "toastError",
  "windowClose",
];

const SAMPLE_SLIDER_MARKS: SliderMark[] = [
  { at: 0.12, tone: "weak", out: true },
  { at: 0.24, tone: "weak", out: false },
  { at: 0.38, tone: "fair", out: false },
  { at: 0.46, tone: "fair", out: false },
  { at: 0.61, tone: "good", out: false },
  { at: 0.74, tone: "good", out: false },
  { at: 0.88, tone: "good", out: true },
];

const NOW = Date.now();
const SPARK_VALUES = [3.82, 3.89, 3.95, 4.08, 4.14, 4.09, 4.02, 3.96, 3.91, 4.04, 4.12];
const SPARK_TIMES = SPARK_VALUES.map((_, i) => NOW - (SPARK_VALUES.length - 1 - i) * 6 * 3600_000);

function copyText(value: string, label = value): void {
  navigator.clipboard?.writeText(value).catch(() => undefined);
  toast(`Скопировано: ${label}`);
}

function Card({ title, meta, flush, children }: { title: string; meta?: string; flush?: boolean; children: ReactNode }) {
  return (
    <div className="sc-card">
      <div className="sc-card-head">
        <span className="sc-card-title">{title}</span>
        {meta ? <span className="sc-card-meta">{meta}</span> : null}
      </div>
      <div className={["sc-card-body", flush ? "flush" : ""].join(" ")}>{children}</div>
    </div>
  );
}

export const WEB_SECTIONS = [
  { id: "web-tokens", label: "Токены и темы" },
  { id: "web-buttons", label: "Кнопки и чипы" },
  { id: "web-inputs", label: "Поля и слайдеры" },
  { id: "web-lists", label: "Группы и строки" },
  { id: "web-indicators", label: "Аватары и индикаторы" },
  { id: "web-chat", label: "Чат, композер, карточки" },
  { id: "web-overlays", label: "Диалоги, шторки, меню" },
  { id: "web-icons", label: "Иконки" },
] as const;

export function WebPalette({
  activeTheme,
  onSelectTheme,
  query,
}: {
  activeTheme: Theme;
  onSelectTheme: (id: string) => void;
  query: string;
}) {
  // Interactive control states
  const [floodOn, setFloodOn] = useState(true);
  const [segment, setSegment] = useState<"ble" | "serial" | "tcp">("ble");
  const [chips, setChips] = useState<Record<string, boolean>>({ all: true, unread: false, repeaters: true, sensors: false });
  const [searchVal, setSearchVal] = useState("Ретранслятор");
  const [passwordVal, setPasswordVal] = useState("meshcore-secret");
  const [selectVal, setSelectVal] = useState("eu868");
  const [toggleVal, setToggleVal] = useState(true);
  const [singleSlider, setSingleSlider] = useState<[number]>([0.35]);
  const [rangeSlider, setRangeSlider] = useState<[number, number]>([0.2, 0.82]);

  // Grouped rows state
  const [switchRowOn, setSwitchRowOn] = useState(true);
  const [selectRowVal, setSelectRowVal] = useState<"all" | "mentions" | "none">("mentions");
  const [stepperVal, setStepperVal] = useState(3);
  const [choiceVal, setChoiceVal] = useState<"fast" | "balanced" | "long">("balanced");
  const [actionBusy, setActionBusy] = useState(false);

  // Overlays state
  const [dialogOpen, setDialogOpen] = useState(false);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [dangerConfirmOpen, setDangerConfirmOpen] = useState(false);
  const [promptOpen, setPromptOpen] = useState(false);
  const [sheetOpen, setSheetOpen] = useState(false);
  const [searchSheetOpen, setSearchSheetOpen] = useState(false);
  const [sheetQuery, setSheetQuery] = useState("");
  const [menuToggle, setMenuToggle] = useState(true);

  // Chat & icons state
  const [composeText, setComposeText] = useState("Привет из #test! Проверка сигнала +7.5 дБ");
  const [iconSize, setIconSize] = useState(20);
  const [iconFilter, setIconFilter] = useState<"all" | "android" | "web-only">("all");

  const q = query.trim().toLowerCase();
  const match = (text: string) => !q || text.toLowerCase().includes(q);

  const visibleIcons = ICON_CATALOG.filter((entry) => {
    if (iconFilter === "android" && !entry.androidName) return false;
    if (iconFilter === "web-only" && entry.androidName) return false;
    return match(`${entry.name} ${entry.androidName ?? ""} ${entry.group}`);
  });

  const sampleSheetItems = ["Северный ретранслятор", "База Омск-1", "Датчик крыши", "Алиса 🦊", "Чат #test", "Комната дежурных"].filter((item) =>
    item.toLowerCase().includes(sheetQuery.trim().toLowerCase()),
  );

  return (
    <>
      {/* 1. TOKENS & THEMES */}
      {match("токены темы цвета палитра типографика шрифты радиусы отступы theme tokens colors typography") ? (
        <section id="web-tokens" className="sc-section">
          <div className="sc-section-head">
            <h2>Токены темы и типографика</h2>
            <span className="sc-source">apps/web/src/theme/themes.ts · styles/base.css · styles/looks.css</span>
          </div>

          <Card title={`12 тем приложения (активна: ${t(activeTheme.name)})`} meta={activeTheme.look ? `look: "${activeTheme.look}"` : activeTheme.appearance}>
            <div className="sc-theme-strip">
              {themes.map((theme) => (
                <button
                  key={theme.id}
                  type="button"
                  className={["sc-theme-pill", theme.id === activeTheme.id ? "on" : ""].join(" ")}
                  onClick={() => onSelectTheme(theme.id)}
                >
                  <span className="sc-theme-dots" aria-hidden="true">
                    <i style={{ background: theme.tokens.bg }} />
                    <i style={{ background: theme.tokens.panel }} />
                    <i style={{ background: theme.tokens.accent }} />
                    <i style={{ background: theme.tokens.bubbleOut }} />
                  </span>
                  <span>{t(theme.name)}</span>
                </button>
              ))}
            </div>

            <span className="sc-sublabel">Основные токены (клик копирует CSS-переменную)</span>
            <div className="sc-swatches">
              {THEME_TOKEN_LIST.map((token) => {
                const varName = cssVariable(token);
                const hex = activeTheme.tokens[token];
                return (
                  <button key={token} type="button" className="sc-swatch" onClick={() => copyText(`var(${varName})`, `${varName} (${hex})`)}>
                    <span className="sc-swatch-chip" style={{ background: `var(${varName})` }} />
                    <span className="sc-swatch-info">
                      <span className="sc-swatch-name">{varName}</span>
                      <span className="sc-swatch-hex">{hex}</span>
                    </span>
                  </button>
                );
              })}
              {COMPUTED_TOKENS.map((item) => (
                <button key={item.name} type="button" className="sc-swatch" onClick={() => copyText(`var(${item.name})`, item.name)}>
                  <span className="sc-swatch-chip" style={{ background: item.css }} />
                  <span className="sc-swatch-info">
                    <span className="sc-swatch-name">{item.name}</span>
                    <span className="sc-swatch-hex">color-mix</span>
                  </span>
                </button>
              ))}
            </div>

            {activeTheme.bubble ? (
              <>
                <span className="sc-sublabel">BubblePalette (инвертированные пузыри для {t(activeTheme.name)})</span>
                <div className="sc-swatches">
                  {BUBBLE_TOKEN_LIST.map((token) => {
                    const varName = bubbleVariable(token);
                    const hex = activeTheme.bubble![token];
                    return (
                      <button key={token} type="button" className="sc-swatch" onClick={() => copyText(`var(${varName})`, `${varName} (${hex})`)}>
                        <span className="sc-swatch-chip" style={{ background: hex }} />
                        <span className="sc-swatch-info">
                          <span className="sc-swatch-name">{varName}</span>
                          <span className="sc-swatch-hex">{hex}</span>
                        </span>
                      </button>
                    );
                  })}
                </div>
              </>
            ) : null}

            <span className="sc-sublabel">Общие токены (sharedTokens — тосты и системные акценты)</span>
            <div className="sc-swatches">
              {SHARED_TOKEN_LIST.map((token) => {
                const varName = cssVariable(token);
                const val = sharedTokens[token];
                return (
                  <button key={token} type="button" className="sc-swatch" onClick={() => copyText(`var(${varName})`, varName)}>
                    <span className="sc-swatch-chip" style={{ background: val }} />
                    <span className="sc-swatch-info">
                      <span className="sc-swatch-name">{varName}</span>
                      <span className="sc-swatch-hex">{val}</span>
                    </span>
                  </button>
                );
              })}
            </div>
          </Card>

          <div className="sc-grid">
            <Card title="Шкала типографики" meta="--text-xs .. --text-xl">
              <div style={{ fontSize: "var(--text-xl)", fontWeight: 600 }}>text-xl · Заголовок экрана (18px × scale)</div>
              <div style={{ fontSize: "var(--text-lg)", fontWeight: 600 }}>text-lg · Заголовок карточки (15px × scale)</div>
              <div style={{ fontSize: "var(--text-base)" }}>text-base · Основной текст интерфейса (13px × scale)</div>
              <div style={{ fontSize: "var(--text-sm)", color: "var(--text-muted)" }}>text-sm · Вторичный текст и подписи (12px × scale)</div>
              <div style={{ fontSize: "var(--text-xs)", color: "var(--text-faint)" }}>text-xs · Метки, счётчики и подсказки (11px × scale)</div>
              <div className="mono" style={{ color: "var(--text-muted)" }}>
                .mono · 869.525 MHz · SF11 · BW 250 kHz · 4A7F2C90
              </div>
            </Card>

            <Card title="Сетка, высоты контролов и радиусы" meta="4px grid · 3 heights">
              <div className="sc-row">
                <span className="sc-swatch" style={{ cursor: "default", padding: "4px 10px", height: "var(--control-h-sm)" }}>
                  --control-h-sm (24px)
                </span>
                <span className="sc-swatch" style={{ cursor: "default", padding: "4px 10px", height: "var(--control-h)" }}>
                  --control-h (32px)
                </span>
                <span className="sc-swatch" style={{ cursor: "default", padding: "4px 10px", height: "var(--control-h-lg)" }}>
                  --control-h-lg (40px)
                </span>
              </div>
              <div className="sc-row">
                {[
                  { label: "--radius (4px)", r: "var(--radius)" },
                  { label: "--radius-lg (8px)", r: "var(--radius-lg)" },
                  { label: "--radius-bubble (12px)", r: "var(--radius-bubble)" },
                ].map((item) => (
                  <div
                    key={item.label}
                    style={{
                      padding: "8px 12px",
                      border: "1px solid var(--border-strong)",
                      borderRadius: item.r,
                      background: "var(--panel)",
                      fontSize: "var(--text-xs)",
                    }}
                  >
                    {item.label}
                  </div>
                ))}
              </div>
              <div className="sc-row">
                {[1, 2, 3, 4, 5, 6].map((n) => (
                  <div key={n} className="sc-col" style={{ gap: 4, alignItems: "center" }}>
                    <div style={{ width: `var(--space-${n})`, height: 14, background: "var(--accent)", borderRadius: 2 }} />
                    <span className="sc-card-meta">s{n}</span>
                  </div>
                ))}
              </div>
            </Card>
          </div>
        </section>
      ) : null}

      {/* 2. BUTTONS, SEGMENTED & CHIPS */}
      {match("кнопки button iconbutton segmented chip quiet-chip переключатели link") ? (
        <section id="web-buttons" className="sc-section">
          <div className="sc-section-head">
            <h2>Кнопки, сегменты и чипы</h2>
            <span className="sc-source">apps/web/src/ui/Button.tsx · styles/controls.css</span>
          </div>

          <div className="sc-grid">
            <Card title="Button · варианты и состояния" meta="default · primary · danger · ghost">
              <div className="sc-row">
                <Button onClick={() => toast("Нажата Default")}>Default</Button>
                <Button variant="primary" onClick={() => toast("Нажата Primary")}>
                  Primary
                </Button>
                <Button variant="danger" onClick={() => toast("Опасное действие", "error")}>
                  Danger
                </Button>
                <Button variant="ghost">Ghost</Button>
              </div>
              <div className="sc-row">
                <Button variant="primary">
                  <PlusIcon size={15} /> Новый чат
                </Button>
                <Button>
                  <RefreshIcon size={15} /> Обновить
                </Button>
                <Button variant="danger">
                  <TrashIcon size={15} /> Удалить
                </Button>
              </div>
              <div className="sc-row">
                <Button busy>Busy</Button>
                <Button variant="primary" busy>
                  Busy Primary
                </Button>
                <Button disabled>Disabled</Button>
                <Button variant="primary" disabled>
                  Disabled
                </Button>
              </div>
            </Card>

            <Card title="Button · размеры, IconButton и .link" meta="sm · default · lg">
              <div className="sc-row">
                <Button size="sm">Small (24px)</Button>
                <Button>Default (32px)</Button>
                <Button size="lg" variant="primary">
                  Large (40px)
                </Button>
              </div>
              <div className="sc-row">
                <IconButton label="Поиск" onClick={() => toast("IconButton")}>
                  <SlidersIcon size={16} />
                </IconButton>
                <IconButton label="Всегда флудом" className={floodOn ? "on" : ""} onClick={() => setFloodOn((v) => !v)}>
                  <WavesIcon size={16} />
                </IconButton>
                <IconButton label="Отключено" disabled>
                  <PinIcon size={16} />
                </IconButton>
                <button type="button" className="link" onClick={() => toast("Нажата .link")}>
                  Текстовая ссылка (.link)
                </button>
              </div>
            </Card>

            <Card title="Segmented control" meta=".segmented">
              <div className="segmented" role="tablist">
                <button type="button" className={segment === "ble" ? "on" : ""} onClick={() => setSegment("ble")}>
                  <BluetoothIcon size={15} /> Bluetooth
                </button>
                <button type="button" className={segment === "serial" ? "on" : ""} onClick={() => setSegment("serial")}>
                  <UsbIcon size={15} /> USB
                </button>
                <button type="button" className={segment === "tcp" ? "on" : ""} onClick={() => setSegment("tcp")}>
                  <WifiIcon size={15} /> Сеть
                </button>
              </div>
              <span className="field-hint">Выбранный способ подключения: {segment.toUpperCase()}</span>
            </Card>

            <Card title="Chips и QuietChip" meta=".chips · .chip · .quiet-chip">
              <div className="chips" style={{ padding: 0 }}>
                {[
                  { id: "all", label: "Все" },
                  { id: "unread", label: "Непрочитанные" },
                  { id: "repeaters", label: "Ретрансляторы" },
                  { id: "sensors", label: "Датчики" },
                ].map((c) => (
                  <button
                    key={c.id}
                    type="button"
                    className={["chip", chips[c.id] ? "on" : ""].join(" ")}
                    onClick={() => setChips((prev) => ({ ...prev, [c.id]: !prev[c.id] }))}
                  >
                    {c.label}
                  </button>
                ))}
              </div>
              <div className="sc-row">
                <button type="button" className="quiet-chip" onClick={() => toast("Режим тишины: до 08:00")}>
                  <MoonIcon size={14} /> 2 ч
                </button>
                <button type="button" className="quiet-chip bare" aria-label="Не беспокоить" onClick={() => toast("Без звука до выключения")}>
                  <MoonIcon size={14} />
                </button>
              </div>
            </Card>
          </div>
        </section>
      ) : null}

      {/* 3. INPUTS & SLIDERS */}
      {match("поля ввод input password search select toggle slider markedslider формы") ? (
        <section id="web-inputs" className="sc-section">
          <div className="sc-section-head">
            <h2>Поля ввода и слайдеры</h2>
            <span className="sc-source">apps/web/src/ui/Field.tsx · apps/web/src/ui/Slider.tsx</span>
          </div>

          <div className="sc-grid">
            <Card title="Field, Input, PasswordInput, Select" meta="ui/Field.tsx">
              <Field label="Имя узла" hint="Видно другим участникам сети в объявлениях.">
                <Input defaultValue="Ommesh-Base" placeholder="Например, Север-1" />
              </Field>
              <Field label="Публичный канал (.input-prefixed)">
                <span className="input-prefixed">
                  <span className="input-prefix">#</span>
                  <Input defaultValue="test" />
                </span>
              </Field>
              <Field label="Пароль ретранслятора (PasswordInput)">
                <PasswordInput value={passwordVal} onChange={(e) => setPasswordVal(e.target.value)} />
              </Field>
              <div className="two">
                <Field label="Регион (Select)">
                  <Select value={selectVal} onChange={(e) => setSelectVal(e.target.value)}>
                    <option value="eu868">EU / RU 868 MHz</option>
                    <option value="us915">US 915 MHz</option>
                    <option value="eu433">EU 433 MHz</option>
                  </Select>
                </Field>
                <Field label="Отключённое поле">
                  <Input value="Только чтение" disabled />
                </Field>
              </div>
            </Card>

            <Card title="SearchField, Toggle, Textarea" meta="ui/Field.tsx">
              <SearchField
                value={searchVal}
                onValue={setSearchVal}
                placeholder="Поиск узлов и чатов"
                note={<span className="search-note">12 из 48</span>}
              />
              <Toggle
                label="Автоматически принимать контакты"
                hint="Новые объявления сразу попадают в список."
                checked={toggleVal}
                onChange={setToggleVal}
              />
              <Field label="Многострочное поле (textarea.input)">
                <textarea className="input" rows={3} defaultValue="Описание антенны: 5.8 dBi на мачте 12 м, высота над уровнем моря 118 м." />
              </Field>
            </Card>

            <Card title="MarkedSlider · один ползунок" meta="ui/Slider.tsx">
              <MarkedSlider
                values={singleSlider}
                onChange={(v) => setSingleSlider([v[0] ?? 0])}
                marks={SAMPLE_SLIDER_MARKS.map((m) => ({ ...m, out: m.at < singleSlider[0] }))}
                ticks={[0.3, 0.55]}
                scale={[
                  { at: 0, text: "-15 дБ" },
                  { at: 0.5, text: "0 дБ" },
                  { at: 1, text: "+15 дБ" },
                ]}
                names={["Минимальный SNR"]}
                texts={[`${Math.round(singleSlider[0] * 30 - 15)} дБ`]}
              />
              <span className="field-hint">Порог SNR: {Math.round(singleSlider[0] * 30 - 15)} дБ (отсекаются точки левее)</span>
            </Card>

            <Card title="MarkedSlider · диапазон (два ползунка)" meta="ui/Slider.tsx">
              <MarkedSlider
                values={rangeSlider}
                onChange={(v) => setRangeSlider([v[0] ?? 0, v[1] ?? 1])}
                marks={SAMPLE_SLIDER_MARKS.map((m) => ({ ...m, out: m.at < rangeSlider[0] || m.at > rangeSlider[1] }))}
                ticks={[0.3, 0.6]}
                scale={[
                  { at: 0, text: "0 км" },
                  { at: 0.5, text: "25 км" },
                  { at: 1, text: "50 км" },
                ]}
                names={["От", "До"]}
                texts={[`${Math.round(rangeSlider[0] * 50)} км`, `${Math.round(rangeSlider[1] * 50)} км`]}
              />
              <span className="field-hint">
                Диапазон дистанции: {Math.round(rangeSlider[0] * 50)} – {Math.round(rangeSlider[1] * 50)} км
              </span>
            </Card>
          </div>
        </section>
      ) : null}

      {/* 4. GROUPED ROWS & SECTIONS */}
      {match("группы строки настройки group linkrow actionrow switchrow selectrow stepperrow choicerow inforow section row") ? (
        <section id="web-lists" className="sc-section">
          <div className="sc-section-head">
            <h2>Группы настроек и карточки</h2>
            <span className="sc-source">apps/web/src/ui/List.tsx · apps/web/src/ui/Field.tsx · styles/rows.css</span>
          </div>

          <div className="sc-grid-wide">
            <Card title="Group + все типы строк (List.tsx)" meta="Link · Action · Switch · Select · Stepper · Info" flush>
              <Group title="Настройки радио" note="Строки с иконкой волны (AirMark) выходят в эфир и тратят airtime.">
                <LinkRow
                  icon={<PaletteIcon size={16} />}
                  label="Тема оформления"
                  hint="Цвета интерфейса и вид пузырей"
                  value={t(activeTheme.name)}
                  onClick={() => toast("Открыт выбор темы")}
                />
                <LinkRow
                  icon={<ShieldIcon size={16} />}
                  label="Доверенные контакты"
                  value="14 контактов · 3 канала"
                  tone="accent"
                  onClick={() => toast("Доверенные контакты")}
                />
                <SwitchRow
                  icon={<BellIcon size={16} />}
                  label="Уведомления о сообщениях"
                  hint="Звук и баннер в приложении"
                  checked={switchRowOn}
                  onChange={setSwitchRowOn}
                />
                <SelectRow
                  icon={<SlidersIcon size={16} />}
                  label="Режим оповещений"
                  value={selectRowVal}
                  options={[
                    { value: "all", label: "Все сообщения" },
                    { value: "mentions", label: "Только упоминания" },
                    { value: "none", label: "Без звука" },
                  ]}
                  onChange={setSelectRowVal}
                />
                <StepperRow
                  icon={<RefreshIcon size={16} />}
                  label="Повторов доставки"
                  value={stepperVal}
                  min={1}
                  max={6}
                  format={(n) => `${n}×`}
                  onChange={setStepperVal}
                />
                <ActionRow
                  icon={<AirIcon size={16} />}
                  label="Отправить объявление поблизости"
                  hint="Нулевой хоп (0-hop)"
                  air
                  busy={actionBusy}
                  onClick={() => {
                    setActionBusy(true);
                    setTimeout(() => {
                      setActionBusy(false);
                      toast("Объявление отправлено в эфир");
                    }, 900);
                  }}
                />
                <InfoRow icon={<RadioIcon size={16} />} label="Публичный ключ" mono>
                  4A7F2C90E1B8
                </InfoRow>
                <ActionRow icon={<TrashIcon size={16} />} label="Очистить кэш маршрутов" danger onClick={() => toast("Маршруты сброшены", "error")} />
              </Group>
            </Card>

            <div className="sc-col">
              <Card title="ChoiceRow + Block" meta="radio group" flush>
                <Group title="Профиль модуляции">
                  <ChoiceRow
                    label="Быстрый"
                    hint="Короткое время в эфире, меньшая дальность"
                    value="SF9 · BW 250"
                    checked={choiceVal === "fast"}
                    onSelect={() => setChoiceVal("fast")}
                  />
                  <ChoiceRow
                    label="Сбалансированный"
                    hint="Рекомендуется для города"
                    value="SF11 · BW 250"
                    checked={choiceVal === "balanced"}
                    onSelect={() => setChoiceVal("balanced")}
                  />
                  <ChoiceRow
                    label="Дальнобойный"
                    hint="Максимальная чувствительность"
                    value="SF12 · BW 125"
                    checked={choiceVal === "long"}
                    onSelect={() => setChoiceVal("long")}
                  />
                  <Block>
                    <span className="field-hint">Block внутри Group: произвольный контент, форма или график с тем же разделителем.</span>
                  </Block>
                </Group>
              </Card>

              <Card title="Section + Row (.kv)" meta="ui/Field.tsx · styles/cards.css">
                <Section
                  title="Статус узла"
                  actions={
                    <Button size="sm" onClick={() => toast("Запрошен статус")}>
                      Обновить
                    </Button>
                  }
                >
                  <div className="kv-grid">
                    <Row label="Прошивка">v1.17.1 (proto 13)</Row>
                    <Row label="Напряжение батареи">
                      <span className="ok">4.12 В · 92%</span>
                    </Row>
                    <Row label="Шумовая полка" onClick={() => toast("Скопировано -114 дБм")}>
                      <span className="mono">-114 дБм</span>
                      <CopyIcon size={14} />
                    </Row>
                  </div>
                </Section>
              </Card>
            </div>
          </div>
        </section>
      ) : null}

      {/* 5. AVATARS, INDICATORS & TELEMETRY */}
      {match("аватары avatar индикаторы signalbars badge dot spinner star radiotag queuepill sparkline") ? (
        <section id="web-indicators" className="sc-section">
          <div className="sc-section-head">
            <h2>Аватары, статусы и телеметрия</h2>
            <span className="sc-source">Avatar.tsx · connect/parts.tsx · RadioTag.tsx · QueuePill.tsx · Sparkline.tsx</span>
          </div>

          <div className="sc-grid">
            <Card title="Avatar · люди, роли узлов, каналы" meta="OKLCH hash hue">
              <div className="sc-row">
                <Avatar name="Алексей Соколов" size={40} />
                <Avatar name="Мария К." size={40} />
                <Avatar name="Алиса 🦊" size={40} />
                <Avatar name="Ретранслятор-1" type={AdvType.Repeater} size={40} />
                <Avatar name="Комната Юг" type={AdvType.Room} size={40} />
                <Avatar name="Датчик крыши" type={AdvType.Sensor} size={40} />
              </div>
              <div className="sc-row">
                <Avatar name="#public" channel="public" size={36} />
                <Avatar name="Секретный" channel="private" size={36} />
                <Avatar name="Открытый" channel="keyless" size={36} />
                <Avatar name="Mini" size={22} />
                <Avatar name="Base" size={32} />
                <Avatar name="Hero" size={52} />
              </div>
              <div className="sc-row">
                <SenderName name="Алексей Соколов" />
                <SenderName name="Мария К." />
                <SenderName name="Алиса 🦊" />
              </div>
            </Card>

            <Card title="SignalBars, бейджи и индикаторы" meta="controls.css · connect-ways.css">
              <div className="sc-row">
                <SignalBars rssi={-52} />
                <SignalBars rssi={-68} />
                <SignalBars rssi={-84} />
                <SignalBars rssi={-102} />
                <SignalBars rssi={null} />
              </div>
              <div className="sc-row">
                <span className="badge">3</span>
                <span className="badge">99+</span>
                <span className="badge react" aria-label="Новая реакция">
                  <HeartFilledIcon size={10} />
                </span>
                <span className="dot" title="Idle" />
                <span className="dot on" title="Online" />
                <span className="dot off" title="Offline" />
                <span className="spinner" aria-label="Загрузка" />
                <span className="star">
                  <StarFilledIcon size={14} />
                </span>
                <AirMark />
              </div>
              <div className="sc-row">
                <span className="ok">Отличный (.ok)</span>
                <span className="warn">Средний (.warn)</span>
                <span className="danger">Слабый (.danger)</span>
              </div>
            </Card>

            <Card title="RadioTag и QueuePill" meta="RadioTag.tsx · QueuePill.tsx">
              <div className="sc-row">
                <button type="button" className="radio-tag" onClick={() => toast("Радиостанция подключена")}>
                  <span className="radio-tag-name">Heltec V3</span>
                  <span className="radio-tag-charge">84%</span>
                </button>
                <button type="button" className="radio-tag" onClick={() => toast("Низкий заряд батареи")}>
                  <span className="radio-tag-name">T-Deck</span>
                  <span className="radio-tag-charge low">
                    <AlertIcon size={11} /> 14%
                  </span>
                </button>
                <button type="button" className="radio-tag off" onClick={() => toast("Нет связи с радио")}>
                  <span className="dot off" />
                  <span className="radio-tag-name">RAK4631</span>
                </button>
              </div>
              <div className="sc-row">
                <span className="queue">
                  <span className="dot" />
                  <span className="queue-label">Очередь свободна</span>
                </span>
                <span className="queue busy">
                  <span className="spinner" />
                  <span className="queue-label">Телеметрия · 1.4 с</span>
                  <button type="button" className="queue-more" onClick={() => toast("Отменено 2 запроса в очереди")}>
                    +2
                  </button>
                </span>
              </div>
            </Card>

            <Card title="Sparkline · график телеметрии (наведите курсор)" meta="node/Sparkline.tsx">
              <div className="sc-col" style={{ gap: 6 }}>
                <Sparkline values={SPARK_VALUES} times={SPARK_TIMES} unit="В" digits={2} />
              </div>
            </Card>
          </div>
        </section>
      ) : null}

      {/* 6. CHAT BUBBLES, COMPOSER & NOTICES */}
      {match("чат сообщения пузыри bubble composer композер реакции reactions noticecard уведомления") ? (
        <section id="web-chat" className="sc-section">
          <div className="sc-section-head">
            <h2>Сообщения, композер и карточки уведомлений</h2>
            <span className="sc-source">styles/messages.css · styles/composer.css · NoticeCard.tsx</span>
          </div>

          <div className="sc-grid-wide">
            <Card title="Пузыри сообщений, реакции и маркеры" meta="messages.css · Marked.tsx">
              <div className="sc-chat-stage">
                <div className="day">Сегодня</div>

                <div className="msg lead">
                  <span className="msg-avatar">
                    <Avatar name="Алиса 🦊" size={28} />
                  </span>
                  <div className="msg-col">
                    <div className="bubble">
                      <SenderName name="Алиса 🦊" />
                      <div>{marked("Слышу ретранслятор Север-1 чисто, SNR +8.5 дБ!", "Север-1")}</div>
                      <span className="msg-meta">
                        <span>11:42</span>
                      </span>
                    </div>
                    <span className="msg-reacts">
                      <button type="button" className="react-chip mine" onClick={() => toast("Реакция 👍")}>
                        <span className="react-emoji">👍</span>
                        <span>3</span>
                      </button>
                      <button type="button" className="react-chip waiting" onClick={() => toast("Ожидает ретрансляции")}>
                        <span className="react-emoji">📡</span>
                        <span>1</span>
                      </button>
                      <button type="button" className="react-chip unheard" onClick={() => toast("Повтор реакции")}>
                        <span className="react-emoji">🔥</span>
                        <span>1</span>
                        <RefreshIcon size={12} strokeWidth={2.6} />
                      </button>
                    </span>
                  </div>
                </div>

                <div className="unread-line">Новые сообщения</div>

                <div className="msg out">
                  <div className="msg-col">
                    <div className="bubble">
                      Отлично! Проверил маршрут в 2 хопа, задержка минимальная.
                      <span className="msg-meta">
                        <span>11:43</span>
                        <DoubleCheckIcon size={13} />
                      </span>
                    </div>
                  </div>
                </div>

                <div className="msg out">
                  <div className="msg-col">
                    <div className="bubble bad">
                      Тест на предельной дистанции (не услышано ретранслятором)
                      <span className="msg-meta">
                        <span>11:45</span>
                        <AlertIcon size={12} />
                      </span>
                      <button type="button" className="msg-strip" onClick={() => toast("Повторная отправка сообщения")}>
                        <RefreshIcon size={13} />
                        <span className="msg-strip-label">Никто не ретранслировал · повторить</span>
                      </button>
                    </div>
                  </div>
                </div>
              </div>
            </Card>

            <div className="sc-col">
              <Card title="Композер сообщения (.compose)" meta="нормальный и оффлайн (.waiting)">
                <div className="compose" style={{ padding: 0, background: "transparent" }}>
                  <div className="compose-box">
                    <div className="compose-row">
                      <IconButton label="Вложение" onClick={() => toast("Меню вложений")}>
                        <AttachIcon size={18} />
                      </IconButton>
                      <div className="compose-field">
                        <textarea
                          rows={1}
                          value={composeText}
                          onChange={(e) => setComposeText(e.target.value)}
                          placeholder="Сообщение…"
                          style={{ width: "100%", background: "transparent", color: "var(--text)", resize: "none", outline: "none" }}
                        />
                      </div>
                      <IconButton label="Отправить" className="on" onClick={() => toast(`Отправлено (${composeText.length} симв.)`)}>
                        <SendIcon size={17} />
                      </IconButton>
                    </div>
                  </div>
                </div>

                <span className="sc-sublabel">Оффлайн-очередь (.compose.waiting)</span>
                <div className="compose waiting" style={{ padding: 0, background: "transparent" }}>
                  <div className="compose-box">
                    <div className="compose-row">
                      <div className="compose-field">
                        <input
                          value="Уйдёт, когда радио подключится…"
                          readOnly
                          style={{ width: "100%", background: "transparent", color: "var(--text-muted)", outline: "none" }}
                        />
                      </div>
                      <IconButton label="В очередь" disabled>
                        <SendIcon size={17} />
                      </IconButton>
                    </div>
                  </div>
                </div>
              </Card>

              <Card title="NoticeCard + NoticeReply" meta="components/NoticeCard.tsx">
                <div className="sc-notice-wrap">
                  <NoticeCard
                    title="Алиса 🦊 в #test"
                    body="Кто сейчас на частоте? Проверяю новую антенну на крыше."
                    face={{ name: "Алиса 🦊", type: AdvType.Chat }}
                    onOpen={() => toast("Открыт чат #test")}
                    onClose={() => toast("Уведомление скрыто")}
                  >
                    <NoticeReply
                      onReply={(msg) => toast(`Быстрый ответ: «${msg}»`)}
                      onRead={() => toast("Отмечено прочитанным")}
                      onBusy={() => undefined}
                    />
                  </NoticeCard>
                </div>
              </Card>
            </div>
          </div>
        </section>
      ) : null}

      {/* 7. OVERLAYS */}
      {match("оверлеи диалоги dialog confirm prompt sheet шторка меню menu toast тост") ? (
        <section id="web-overlays" className="sc-section">
          <div className="sc-section-head">
            <h2>Диалоги, шторки, контекстные меню и тосты</h2>
            <span className="sc-source">ui/Dialog.tsx · ui/Sheet.tsx · ui/Menu.tsx · lib/toast.ts</span>
          </div>

          <div className="sc-grid">
            <Card title="Dialog, Confirm, Prompt" meta="нативный <dialog>">
              <div className="sc-row">
                <Button onClick={() => setDialogOpen(true)}>Открыть Dialog</Button>
                <Button variant="primary" onClick={() => setConfirmOpen(true)}>
                  Confirm
                </Button>
                <Button variant="danger" onClick={() => setDangerConfirmOpen(true)}>
                  Danger Confirm
                </Button>
                <Button onClick={() => setPromptOpen(true)}>Prompt</Button>
              </div>
              <span className="field-hint">Поддерживают Escape, клик по подложке и асинхронный busy-спиннер.</span>
            </Card>

            <Card title="Sheet и MenuHost" meta="шторка снизу / поповер">
              <div className="sc-row">
                <Button onClick={() => setSheetOpen(true)}>Открыть Sheet</Button>
                <Button onClick={() => setSearchSheetOpen(true)}>Sheet с поиском</Button>
                <Button
                  variant="primary"
                  onClick={(e) => {
                    const rect = e.currentTarget.getBoundingClientRect();
                    showMenu(
                      [
                        { label: "Ответить", icon: <ReplyIcon size={16} />, shortcut: "R", onSelect: () => toast("Ответ") },
                        { label: "Закрепить чат", icon: <PinIcon size={16} />, toggle: true, checked: menuToggle, onSelect: () => setMenuToggle((v) => !v) },
                        { label: "Прямой маршрут", icon: <CheckIcon size={16} />, checked: true, onSelect: () => toast("Прямой маршрут") },
                        { label: "Отправить пинг", icon: <AirIcon size={16} />, air: true, group: true, onSelect: () => toast("Пинг в эфире") },
                        { label: "Удалить контакт", icon: <TrashIcon size={16} />, danger: true, onSelect: () => toast("Удалено", "error") },
                      ],
                      { title: "Действия с чатом", at: { x: rect.left, y: rect.bottom + 6 } },
                    );
                  }}
                >
                  <MoreIcon size={15} /> Контекстное меню
                </Button>
              </div>
              <span className="field-hint">На узком экране Sheet и Menu автоматически превращаются в выдвижную шторку свайпом вниз.</span>
            </Card>

            <Card title="ToastHost (живые тосты)" meta="ui/Menu.tsx · lib/toast.ts">
              <div className="sc-row">
                <Button onClick={() => toast("Ссылка скопирована")}>Короткий</Button>
                <Button onClick={() => toast("Контакты обновлены", "", undefined, "Получено 14 узлов с радиостанции")}>С подписью</Button>
                <Button
                  variant="primary"
                  onClick={() =>
                    toast(
                      "Чат скрыт",
                      "",
                      { label: "Отменить", run: () => toast("Чат возвращён") },
                      "Нажмите «Отменить» до конца таймера",
                    )
                  }
                >
                  С кнопкой Undo
                </Button>
                <Button variant="danger" onClick={() => toast("Нет ответа от ретранслятора", "error")}>
                  Ошибка
                </Button>
              </div>
            </Card>
          </div>

          <Dialog
            open={dialogOpen}
            title="Сведения о маршруте"
            onClose={() => setDialogOpen(false)}
            footer={
              <>
                <Button onClick={() => setDialogOpen(false)}>Закрыть</Button>
                <Button
                  variant="primary"
                  onClick={() => {
                    setDialogOpen(false);
                    toast("Маршрут сохранён");
                  }}
                >
                  Сохранить
                </Button>
              </>
            }
          >
            <p className="muted">Нативный элемент &lt;dialog&gt; с заголовком, телом и футером. Автоматически управляет фокусом и Escape.</p>
          </Dialog>

          <Confirm
            open={confirmOpen}
            title="Обновить время на радио?"
            body="Часы радиостанции будут синхронизированы с системным временем этого устройства."
            confirmLabel="Синхронизировать"
            onCancel={() => setConfirmOpen(false)}
            onConfirm={async () => {
              await new Promise((r) => setTimeout(r, 500));
              setConfirmOpen(false);
              toast("Часы синхронизированы");
            }}
          />

          <Confirm
            open={dangerConfirmOpen}
            title="Удалить историю чата?"
            body="Все локальные сообщения будут удалены без возможности восстановления."
            confirmLabel="Удалить"
            danger
            onCancel={() => setDangerConfirmOpen(false)}
            onConfirm={() => {
              setDangerConfirmOpen(false);
              toast("История очищена", "error");
            }}
          />

          <Prompt
            open={promptOpen}
            title="Переименовать канал"
            label="Название канала"
            initial="#field-day"
            placeholder="#test"
            submitLabel="Сохранить"
            onCancel={() => setPromptOpen(false)}
            onSubmit={(val) => {
              setPromptOpen(false);
              toast(`Канал переименован в ${val}`);
            }}
          />

          <Sheet open={sheetOpen} onClose={() => setSheetOpen(false)} title="Параметры ретранслятора">
            <Group title="Быстрые действия">
              <InfoRow icon={<InfoIcon size={16} />} label="Роль">
                Ретранслятор
              </InfoRow>
              <ActionRow
                icon={<AirIcon size={16} />}
                label="Запросить телеметрию"
                air
                onClick={() => {
                  setSheetOpen(false);
                  toast("Запрос телеметрии отправлен");
                }}
              />
            </Group>
          </Sheet>

          <Sheet
            open={searchSheetOpen}
            onClose={() => setSearchSheetOpen(false)}
            title="Выбор контакта"
            find={<SearchField value={sheetQuery} onValue={setSheetQuery} placeholder="Фильтр по имени…" />}
          >
            <Group>
              {sampleSheetItems.map((name) => (
                <LinkRow
                  key={name}
                  icon={<Avatar name={name} size={22} />}
                  label={name}
                  onClick={() => {
                    setSearchSheetOpen(false);
                    toast(`Выбрано: ${name}`);
                  }}
                />
              ))}
            </Group>
          </Sheet>
        </section>
      ) : null}

      {/* 8. ICONS */}
      {match("иконки icons svg") || visibleIcons.length > 0 ? (
        <section id="web-icons" className="sc-section">
          <div className="sc-section-head">
            <h2>Иконки ({visibleIcons.length} из {ICON_CATALOG.length})</h2>
            <span className="sc-source">apps/web/src/components/Icons.tsx · 24×24 viewBox · stroke 1.75</span>
          </div>

          <Card title="Полный набор SVG-иконок (клик копирует JSX)" meta="зелёный бейдж = есть в Android">
            <div className="sc-row" style={{ justifyContent: "space-between" }}>
              <div className="chips" style={{ padding: 0 }}>
                <button type="button" className={["chip", iconFilter === "all" ? "on" : ""].join(" ")} onClick={() => setIconFilter("all")}>
                  Все ({ICON_CATALOG.length})
                </button>
                <button type="button" className={["chip", iconFilter === "android" ? "on" : ""].join(" ")} onClick={() => setIconFilter("android")}>
                  Есть в Android ({ICON_CATALOG.filter((i) => i.androidName).length})
                </button>
                <button type="button" className={["chip", iconFilter === "web-only" ? "on" : ""].join(" ")} onClick={() => setIconFilter("web-only")}>
                  Только Web ({ICON_CATALOG.filter((i) => !i.androidName).length})
                </button>
              </div>
              <div className="sc-row">
                {[14, 16, 20, 24].map((sz) => (
                  <button key={sz} type="button" className={["chip", iconSize === sz ? "on" : ""].join(" ")} onClick={() => setIconSize(sz)}>
                    {sz}px
                  </button>
                ))}
              </div>
            </div>

            <div className="sc-icon-grid">
              {visibleIcons.map(({ name, Component, androidName }) => (
                <button
                  key={name}
                  type="button"
                  className="sc-icon-tile"
                  title={androidName ? `Web: ${name}\nAndroid: ${androidName}` : `Web: ${name}`}
                  onClick={() => copyText(`<${name} size={${iconSize}} />`, name)}
                >
                  {androidName ? <span className="sc-icon-tag">AND</span> : null}
                  <Component size={iconSize} />
                  <span className="sc-icon-name">{name}</span>
                </button>
              ))}
            </div>
          </Card>
        </section>
      ) : null}
    </>
  );
}
