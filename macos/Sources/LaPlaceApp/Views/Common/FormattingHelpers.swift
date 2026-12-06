import Foundation

/// Pure formatting & Pinyin-aware sorting utilities for LaPlace Reader UI.
public enum UIFormatters {
    /// Formats a duration in seconds as human-readable Simplified Chinese text.
    public static func formatDuration(_ seconds: Int) -> String {
        let clamped = max(0, seconds)
        let hours = clamped / 3600
        let minutes = (clamped % 3600) / 60
        let secs = clamped % 60

        if hours > 0 {
            return minutes > 0 ? "\(hours)小时\(minutes)分钟" : "\(hours)小时"
        } else if minutes > 0 {
            return "\(minutes)分钟"
        } else {
            return "\(secs)秒"
        }
    }

    /// Formats a byte count into KB / MB / GB (never emits English words like "Zero KB" or "bytes").
    public static func formatByteCount(_ bytes: Int64) -> String {
        let clamped = max(0, bytes)
        if clamped == 0 {
            return "0 KB"
        }
        let formatter = ByteCountFormatter()
        formatter.countStyle = .file
        formatter.allowsNonnumericFormatting = false
        formatter.allowedUnits = [.useKB, .useMB, .useGB, .useTB]
        return formatter.string(fromByteCount: clamped)
    }

    /// Formats a 0...1 progress value into percentage text like "42%".
    public static func formatPercentage(_ value: Double) -> String {
        let pct = max(0, min(100, Int(round(value * 100))))
        return "\(pct)%"
    }

    /// Returns a Pinyin/Latin-normalized sort key so Chinese book titles and authors sort naturally by Pinyin.
    public static func pinyinSortKey(_ input: String) -> String {
        let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        let mutable = NSMutableString(string: trimmed) as CFMutableString
        CFStringTransform(mutable, nil, kCFStringTransformToLatin, false)
        CFStringTransform(mutable, nil, kCFStringTransformStripCombiningMarks, false)
        return (mutable as String).lowercased()
    }

    /// Formats a Date into short medium date+time or date only in Simplified Chinese.
    public static func formatDate(_ date: Date?, includeTime: Bool = false) -> String {
        guard let date else { return "—" }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_Hans_CN")
        formatter.dateStyle = .medium
        formatter.timeStyle = includeTime ? .short : .none
        return formatter.string(from: date)
    }

    /// Formats a Date into `YYYY-MM-DD`.
    public static func yyyyMMdd(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: date)
    }

    /// Parses a `YYYY-MM-DD` string into a local midnight Date.
    public static func parseYYYYMMDD(_ str: String) -> Date? {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.date(from: str)
    }
}
