import type { ComponentType, SVGProps } from "react";
import * as Icons from "../components/Icons.js";

export interface IconEntry {
  name: string;
  Component: ComponentType<SVGProps<SVGSVGElement> & { size?: number }>;
  androidName: string;
  group: "navigation" | "radio" | "chat" | "map" | "actions" | "status" | "categories";
}

/**
 * Every icon exported by `apps/web/src/components/Icons.tsx`, paired 1-to-1 with its
 * matching symbol in `apps/android/.../ui/components/OmmeshIcons.kt`.
 */
export const ICON_CATALOG: IconEntry[] = [
  // Navigation & sections
  { name: "ChatIcon", Component: Icons.ChatIcon, androidName: "OmmeshChatTabIcon", group: "navigation" },
  { name: "NodesIcon", Component: Icons.NodesIcon, androidName: "OmmeshIcons.Nodes", group: "navigation" },
  { name: "SettingsIcon", Component: Icons.SettingsIcon, androidName: "OmmeshIcons.Settings", group: "navigation" },
  { name: "AppsIcon", Component: Icons.AppsIcon, androidName: "OmmeshIcons.Apps", group: "navigation" },
  { name: "BackIcon", Component: Icons.BackIcon, androidName: "OmmeshIcons.Back", group: "navigation" },
  { name: "ChevronRightIcon", Component: Icons.ChevronRightIcon, androidName: "OmmeshIcons.ChevronRight", group: "navigation" },
  { name: "ChevronDownIcon", Component: Icons.ChevronDownIcon, androidName: "OmmeshIcons.ChevronDown", group: "navigation" },
  { name: "ChevronUpIcon", Component: Icons.ChevronUpIcon, androidName: "OmmeshIcons.ChevronUp", group: "navigation" },
  { name: "UpIcon", Component: Icons.UpIcon, androidName: "OmmeshIcons.Up", group: "navigation" },
  { name: "DownIcon", Component: Icons.DownIcon, androidName: "OmmeshIcons.Down", group: "navigation" },
  { name: "ExternalIcon", Component: Icons.ExternalIcon, androidName: "OmmeshIcons.External", group: "navigation" },

  // Radio, links & node roles
  { name: "RadioIcon", Component: Icons.RadioIcon, androidName: "OmmeshIcons.Radio", group: "radio" },
  { name: "AirIcon", Component: Icons.AirIcon, androidName: "OmmeshIcons.Air", group: "radio" },
  { name: "WavesIcon", Component: Icons.WavesIcon, androidName: "OmmeshIcons.Waves", group: "radio" },
  { name: "BluetoothIcon", Component: Icons.BluetoothIcon, androidName: "OmmeshIcons.Bluetooth", group: "radio" },
  { name: "UsbIcon", Component: Icons.UsbIcon, androidName: "OmmeshIcons.Usb", group: "radio" },
  { name: "WifiIcon", Component: Icons.WifiIcon, androidName: "OmmeshIcons.Wifi", group: "radio" },
  { name: "PhoneIcon", Component: Icons.PhoneIcon, androidName: "OmmeshIcons.Phone", group: "radio" },
  { name: "PortIcon", Component: Icons.PortIcon, androidName: "OmmeshIcons.Port", group: "radio" },
  { name: "RepeaterIcon", Component: Icons.RepeaterIcon, androidName: "OmmeshIcons.Repeater", group: "radio" },
  { name: "RoomIcon", Component: Icons.RoomIcon, androidName: "OmmeshIcons.Room", group: "radio" },
  { name: "SensorIcon", Component: Icons.SensorIcon, androidName: "OmmeshIcons.Sensor", group: "radio" },
  { name: "DirectIcon", Component: Icons.DirectIcon, androidName: "OmmeshIcons.Direct", group: "radio" },
  { name: "PingIcon", Component: Icons.PingIcon, androidName: "OmmeshIcons.Ping", group: "radio" },
  { name: "SignalIcon", Component: Icons.SignalIcon, androidName: "OmmeshIcons.Signal", group: "radio" },
  { name: "BatteryIcon", Component: Icons.BatteryIcon, androidName: "OmmeshIcons.Battery", group: "radio" },
  { name: "PowerIcon", Component: Icons.PowerIcon, androidName: "OmmeshIcons.Power", group: "radio" },
  { name: "LinkOffIcon", Component: Icons.LinkOffIcon, androidName: "OmmeshIcons.LinkOff", group: "radio" },
  { name: "GaugeIcon", Component: Icons.GaugeIcon, androidName: "OmmeshIcons.Gauge", group: "radio" },
  { name: "ChartIcon", Component: Icons.ChartIcon, androidName: "OmmeshIcons.Chart", group: "radio" },
  { name: "TerminalIcon", Component: Icons.TerminalIcon, androidName: "OmmeshIcons.Terminal", group: "radio" },
  { name: "LogIcon", Component: Icons.LogIcon, androidName: "OmmeshIcons.Log", group: "radio" },

  // Chat, contacts & channels
  { name: "SendIcon", Component: Icons.SendIcon, androidName: "OmmeshIcons.Send", group: "chat" },
  { name: "ReplyIcon", Component: Icons.ReplyIcon, androidName: "OmmeshIcons.Reply", group: "chat" },
  { name: "ContactsIcon", Component: Icons.ContactsIcon, androidName: "OmmeshIcons.Contacts", group: "chat" },
  { name: "UsersIcon", Component: Icons.UsersIcon, androidName: "OmmeshIcons.Users", group: "chat" },
  { name: "PersonIcon", Component: Icons.PersonIcon, androidName: "OmmeshIcons.Person", group: "chat" },
  { name: "PersonAddIcon", Component: Icons.PersonAddIcon, androidName: "OmmeshIcons.PersonAdd", group: "chat" },
  { name: "HashIcon", Component: Icons.HashIcon, androidName: "OmmeshIcons.Hash", group: "chat" },
  { name: "AtIcon", Component: Icons.AtIcon, androidName: "OmmeshIcons.At", group: "chat" },
  { name: "LockIcon", Component: Icons.LockIcon, androidName: "OmmeshIcons.Lock", group: "chat" },
  { name: "UnlockIcon", Component: Icons.UnlockIcon, androidName: "OmmeshIcons.Unlock", group: "chat" },
  { name: "KeyIcon", Component: Icons.KeyIcon, androidName: "OmmeshIcons.Key", group: "chat" },
  { name: "AttachIcon", Component: Icons.AttachIcon, androidName: "OmmeshIcons.Attach", group: "chat" },
  { name: "PictureIcon", Component: Icons.PictureIcon, androidName: "OmmeshIcons.Picture", group: "chat" },
  { name: "FileIcon", Component: Icons.FileIcon, androidName: "OmmeshIcons.FileIcon", group: "chat" },
  { name: "ClipboardIcon", Component: Icons.ClipboardIcon, androidName: "OmmeshIcons.Clipboard", group: "chat" },
  { name: "PreviewIcon", Component: Icons.PreviewIcon, androidName: "OmmeshIcons.Preview", group: "chat" },
  { name: "SmileIcon", Component: Icons.SmileIcon, androidName: "OmmeshIcons.Smile", group: "chat" },
  { name: "PinIcon", Component: Icons.PinIcon, androidName: "OmmeshIcons.Pin", group: "chat" },
  { name: "PinOffIcon", Component: Icons.PinOffIcon, androidName: "OmmeshIcons.PinOff", group: "chat" },

  // Map & field tools
  { name: "MapIcon", Component: Icons.MapIcon, androidName: "OmmeshIcons.Map", group: "map" },
  { name: "LocationIcon", Component: Icons.LocationIcon, androidName: "OmmeshIcons.Location", group: "map" },
  { name: "LocateIcon", Component: Icons.LocateIcon, androidName: "OmmeshIcons.Locate", group: "map" },
  { name: "LocateOnIcon", Component: Icons.LocateOnIcon, androidName: "OmmeshIcons.LocateOn", group: "map" },
  { name: "HeadingIcon", Component: Icons.HeadingIcon, androidName: "OmmeshIcons.Heading", group: "map" },
  { name: "CompassIcon", Component: Icons.CompassIcon, androidName: "OmmeshIcons.Compass", group: "map" },
  { name: "FitIcon", Component: Icons.FitIcon, androidName: "OmmeshIcons.Fit", group: "map" },
  { name: "GroupIcon", Component: Icons.GroupIcon, androidName: "OmmeshIcons.Group", group: "map" },
  { name: "SurveyIcon", Component: Icons.SurveyIcon, androidName: "OmmeshIcons.Survey", group: "map" },
  { name: "CoverageIcon", Component: Icons.CoverageIcon, androidName: "OmmeshIcons.Coverage", group: "map" },
  { name: "CloudUpIcon", Component: Icons.CloudUpIcon, androidName: "OmmeshIcons.CloudUp", group: "map" },
  { name: "CloudCheckIcon", Component: Icons.CloudCheckIcon, androidName: "OmmeshIcons.CloudCheck", group: "map" },

  // Actions & controls
  { name: "SearchIcon", Component: Icons.SearchIcon, androidName: "OmmeshIcons.Search", group: "actions" },
  { name: "PlusIcon", Component: Icons.PlusIcon, androidName: "OmmeshIcons.Plus", group: "actions" },
  { name: "MinusIcon", Component: Icons.MinusIcon, androidName: "OmmeshIcons.Minus", group: "actions" },
  { name: "CloseIcon", Component: Icons.CloseIcon, androidName: "OmmeshIcons.Close", group: "actions" },
  { name: "RefreshIcon", Component: Icons.RefreshIcon, androidName: "OmmeshIcons.Refresh", group: "actions" },
  { name: "PlayIcon", Component: Icons.PlayIcon, androidName: "OmmeshIcons.Play", group: "actions" },
  { name: "PauseIcon", Component: Icons.PauseIcon, androidName: "OmmeshIcons.Pause", group: "actions" },
  { name: "StopIcon", Component: Icons.StopIcon, androidName: "OmmeshIcons.Stop", group: "actions" },
  { name: "CopyIcon", Component: Icons.CopyIcon, androidName: "OmmeshIcons.Copy", group: "actions" },
  { name: "ShareIcon", Component: Icons.ShareIcon, androidName: "OmmeshIcons.Share", group: "actions" },
  { name: "SaveIcon", Component: Icons.SaveIcon, androidName: "OmmeshIcons.Save", group: "actions" },
  { name: "EditIcon", Component: Icons.EditIcon, androidName: "OmmeshIcons.Edit", group: "actions" },
  { name: "TrashIcon", Component: Icons.TrashIcon, androidName: "OmmeshIcons.Trash", group: "actions" },
  { name: "SelectIcon", Component: Icons.SelectIcon, androidName: "OmmeshIcons.Select", group: "actions" },
  { name: "BlockIcon", Component: Icons.BlockIcon, androidName: "OmmeshIcons.Block", group: "actions" },
  { name: "SortIcon", Component: Icons.SortIcon, androidName: "OmmeshIcons.Sort", group: "actions" },
  { name: "FilterIcon", Component: Icons.FilterIcon, androidName: "OmmeshIcons.Filter", group: "actions" },
  { name: "SlidersIcon", Component: Icons.SlidersIcon, androidName: "OmmeshIcons.Sliders", group: "actions" },
  { name: "MoreIcon", Component: Icons.MoreIcon, androidName: "OmmeshIcons.More", group: "actions" },
  { name: "EyeIcon", Component: Icons.EyeIcon, androidName: "OmmeshIcons.Eye", group: "actions" },
  { name: "EyeOffIcon", Component: Icons.EyeOffIcon, androidName: "OmmeshIcons.EyeOff", group: "actions" },
  { name: "PaletteIcon", Component: Icons.PaletteIcon, androidName: "OmmeshIcons.Palette", group: "actions" },
  { name: "TextIcon", Component: Icons.TextIcon, androidName: "OmmeshIcons.TextIcon", group: "actions" },

  // Status, notifications & badges
  { name: "CheckIcon", Component: Icons.CheckIcon, androidName: "OmmeshIcons.Check", group: "status" },
  { name: "DoubleCheckIcon", Component: Icons.DoubleCheckIcon, androidName: "OmmeshIcons.DoubleCheck", group: "status" },
  { name: "ClockIcon", Component: Icons.ClockIcon, androidName: "OmmeshIcons.Clock", group: "status" },
  { name: "AlertIcon", Component: Icons.AlertIcon, androidName: "OmmeshIcons.Alert", group: "status" },
  { name: "InfoIcon", Component: Icons.InfoIcon, androidName: "OmmeshIcons.Info", group: "status" },
  { name: "HelpIcon", Component: Icons.HelpIcon, androidName: "OmmeshIcons.Help", group: "status" },
  { name: "ShieldIcon", Component: Icons.ShieldIcon, androidName: "OmmeshIcons.Shield", group: "status" },
  { name: "StarIcon", Component: Icons.StarIcon, androidName: "OmmeshIcons.Star", group: "status" },
  { name: "StarFilledIcon", Component: Icons.StarFilledIcon, androidName: "OmmeshIcons.StarFilled", group: "status" },
  { name: "BellIcon", Component: Icons.BellIcon, androidName: "OmmeshIcons.Bell", group: "status" },
  { name: "BellOffIcon", Component: Icons.BellOffIcon, androidName: "OmmeshIcons.BellOff", group: "status" },
  { name: "MoonIcon", Component: Icons.MoonIcon, androidName: "OmmeshIcons.Moon", group: "status" },
  { name: "SpeakerIcon", Component: Icons.SpeakerIcon, androidName: "OmmeshIcons.Speaker", group: "status" },
  { name: "SoundIcon", Component: Icons.SoundIcon, androidName: "OmmeshIcons.Sound", group: "status" },
  { name: "SoundOffIcon", Component: Icons.SoundOffIcon, androidName: "OmmeshIcons.SoundOff", group: "status" },

  // Emoji picker categories
  { name: "HeartIcon", Component: Icons.HeartIcon, androidName: "OmmeshIcons.Heart", group: "categories" },
  { name: "HeartFilledIcon", Component: Icons.HeartFilledIcon, androidName: "OmmeshIcons.HeartFilled", group: "categories" },
  { name: "SadIcon", Component: Icons.SadIcon, androidName: "OmmeshIcons.Sad", group: "categories" },
  { name: "ThumbUpIcon", Component: Icons.ThumbUpIcon, androidName: "OmmeshIcons.ThumbUp", group: "categories" },
  { name: "ThumbDownIcon", Component: Icons.ThumbDownIcon, androidName: "OmmeshIcons.ThumbDown", group: "categories" },
  { name: "PartyIcon", Component: Icons.PartyIcon, androidName: "OmmeshIcons.Party", group: "categories" },
  { name: "LeafIcon", Component: Icons.LeafIcon, androidName: "OmmeshIcons.Leaf", group: "categories" },
  { name: "CupIcon", Component: Icons.CupIcon, androidName: "OmmeshIcons.Cup", group: "categories" },
  { name: "CarIcon", Component: Icons.CarIcon, androidName: "OmmeshIcons.Car", group: "categories" },
  { name: "BallIcon", Component: Icons.BallIcon, androidName: "OmmeshIcons.Ball", group: "categories" },
  { name: "BulbIcon", Component: Icons.BulbIcon, androidName: "OmmeshIcons.Bulb", group: "categories" },
];
