// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// One JSON value of a backup, with the only reader and writer a backup uses.
///
/// **A scanner of its own, on both platforms.** A backup is a file from somewhere else, and
/// both apps must give the same answer about a damaged one. Foundation and kotlinx do not:
/// they differ on a repeated key, on bare words and on how deep a document may nest, and the
/// Kotlin parser has no depth limit at all. `BackupJson.kt` is this file again, rule for rule,
/// and `Fixtures/backup/cases.json` holds the two together.
///
/// Stricter than JSON in two places nothing this app writes can reach: a repeated key is an
/// error rather than a silent winner, and keys are ASCII, because Swift calls two spellings of
/// one accent the same key and Kotlin does not.
enum BackupJSON: Equatable, Sendable {
    case flag(Bool)
    case number(Double)
    case text(String)
    case list([BackupJSON])
    /// A member that was `null` is not here: null and absent mean the same thing.
    case object([String: BackupJSON])

    struct Malformed: Error {}

    static func whole(_ value: Int) -> BackupJSON { .number(Double(value)) }
}

// MARK: - Reading

extension BackupJSON {
    /// One document and nothing after it. Throws on anything else, never traps.
    static func parse(_ bytes: UnsafeBufferPointer<UInt8>) throws -> BackupJSON {
        var scanner = Scanner(bytes: bytes)
        guard let value = try scanner.value(depth: 0) else { throw Malformed() }
        scanner.skipSpace()
        guard scanner.at == bytes.count else { throw Malformed() }
        return value
    }

    static func parse(_ data: Data) throws -> BackupJSON {
        try data.withUnsafeBytes { try parse($0.bindMemory(to: UInt8.self)) }
    }

    private struct Scanner {
        let bytes: UnsafeBufferPointer<UInt8>
        var at = 0

        private static let quote = UInt8(ascii: "\""), backslash = UInt8(ascii: "\\")

        /// nil is `null`.
        mutating func value(depth: Int) throws -> BackupJSON? {
            skipSpace()
            switch peek {
            case UInt8(ascii: "{"): return try object(depth: depth + 1)
            case UInt8(ascii: "["): return try list(depth: depth + 1)
            case Self.quote: return .text(try string())
            case UInt8(ascii: "t"): try word("true"); return .flag(true)
            case UInt8(ascii: "f"): try word("false"); return .flag(false)
            case UInt8(ascii: "n"): try word("null"); return nil
            default: return .number(try number())
            }
        }

        private var peek: UInt8? { at < bytes.count ? bytes[at] : nil }

        mutating func skipSpace() {
            while let byte = peek, byte == 0x20 || byte == 0x0A || byte == 0x0D || byte == 0x09 { at += 1 }
        }

        private mutating func take(_ character: Unicode.Scalar) throws {
            guard peek == UInt8(ascii: character) else { throw Malformed() }
            at += 1
        }

        private mutating func word(_ word: StaticString) throws {
            for index in 0..<word.utf8CodeUnitCount {
                guard peek == word.utf8Start[index] else { throw Malformed() }
                at += 1
            }
        }

        private mutating func object(depth: Int) throws -> BackupJSON {
            guard depth <= BackupFormat.maxNesting else { throw Malformed() }
            var members: [String: BackupJSON] = [:]
            var nulls: Set<String> = []
            try take("{")
            skipSpace()
            if peek == UInt8(ascii: "}") { at += 1; return .object([:]) }
            while true {
                skipSpace()
                guard peek == Self.quote else { throw Malformed() }
                let key = try string()
                guard key.utf8.allSatisfy({ $0 < 0x80 }), members[key] == nil, !nulls.contains(key)
                else { throw Malformed() }
                skipSpace()
                try take(":")
                if let member = try value(depth: depth) { members[key] = member } else { nulls.insert(key) }
                skipSpace()
                if peek == UInt8(ascii: "}") { at += 1; return .object(members) }
                try take(",")
            }
        }

        private mutating func list(depth: Int) throws -> BackupJSON {
            guard depth <= BackupFormat.maxNesting else { throw Malformed() }
            var elements: [BackupJSON] = []
            try take("[")
            skipSpace()
            if peek == UInt8(ascii: "]") { at += 1; return .list([]) }
            while true {
                guard let element = try value(depth: depth) else { throw Malformed() }
                elements.append(element)
                skipSpace()
                if peek == UInt8(ascii: "]") { at += 1; return .list(elements) }
                try take(",")
            }
        }

        private mutating func string() throws -> String {
            try take("\"")
            let start = at
            while let byte = peek, byte != Self.quote, byte != Self.backslash {
                guard byte >= 0x20 else { throw Malformed() }
                at += 1
            }
            guard peek == Self.backslash else {
                let plain = bytes[start..<at]
                try take("\"")
                return try utf8(plain)
            }
            var text = Array(bytes[start..<at])
            while let byte = peek, byte != Self.quote {
                guard byte >= 0x20 else { throw Malformed() }
                at += 1
                if byte == Self.backslash { try escape(into: &text) } else { text.append(byte) }
            }
            try take("\"")
            return try utf8(text)
        }

        private func utf8(_ bytes: some Collection<UInt8>) throws -> String {
            guard let text = String(validating: bytes, as: UTF8.self) else { throw Malformed() }
            return text
        }

        private mutating func escape(into text: inout [UInt8]) throws {
            guard let byte = peek else { throw Malformed() }
            at += 1
            switch byte {
            case Self.quote, Self.backslash, UInt8(ascii: "/"): text.append(byte)
            case UInt8(ascii: "b"): text.append(0x08)
            case UInt8(ascii: "f"): text.append(0x0C)
            case UInt8(ascii: "n"): text.append(0x0A)
            case UInt8(ascii: "r"): text.append(0x0D)
            case UInt8(ascii: "t"): text.append(0x09)
            case UInt8(ascii: "u"):
                var code = try hex4()
                // Half a pair is not a character, and Swift could not hold one.
                if (0xD800...0xDBFF).contains(code) {
                    try take("\\")
                    try take("u")
                    let low = try hex4()
                    guard (0xDC00...0xDFFF).contains(low) else { throw Malformed() }
                    code = 0x10000 + (code - 0xD800) << 10 + (low - 0xDC00)
                }
                guard let scalar = Unicode.Scalar(code) else { throw Malformed() }
                text.append(contentsOf: UTF8.encode(scalar)!)
            default: throw Malformed()
            }
        }

        private mutating func hex4() throws -> UInt32 {
            var code: UInt32 = 0
            for _ in 0..<4 {
                guard let byte = peek, byte < 0x80, let digit = Character(Unicode.Scalar(byte)).hexDigitValue
                else { throw Malformed() }
                code = code << 4 | UInt32(digit)
                at += 1
            }
            return code
        }

        private mutating func number() throws -> Double {
            let start = at
            if peek == UInt8(ascii: "-") { at += 1 }
            if peek == UInt8(ascii: "0") { at += 1 } else { try digits() }
            if peek == UInt8(ascii: ".") { at += 1; try digits() }
            if peek == UInt8(ascii: "e") || peek == UInt8(ascii: "E") {
                at += 1
                if peek == UInt8(ascii: "+") || peek == UInt8(ascii: "-") { at += 1 }
                try digits()
            }
            guard at - start <= BackupFormat.maxNumberLength else { throw Malformed() }
            // A number too large to hold reads as infinity.
            guard let value = Double(String(decoding: bytes[start..<at], as: UTF8.self)), value.isFinite
            else { throw Malformed() }
            return value
        }

        private mutating func digits() throws {
            let start = at
            while let byte = peek, (0x30...0x39).contains(byte) { at += 1 }
            guard at > start else { throw Malformed() }
        }
    }
}

// MARK: - Writing

extension BackupJSON {
    /// Byte for byte what `BlobCodec` writes for the same value — sorted keys, no spaces, a
    /// whole number without a point, `/` escaped — so a blob taken out of a backup is the
    /// blob the app would have written itself.
    var data: Data {
        var out: [UInt8] = []
        write(into: &out)
        return Data(out)
    }

    func write(into out: inout [UInt8]) {
        switch self {
        case .flag(let flag):
            out.append(contentsOf: (flag ? "true" : "false").utf8)
        case .number(let value):
            // A whole number prints without its point, and minus zero as zero.
            if value == value.rounded(), abs(value) < 1e16 {
                out.append(contentsOf: String(Int64(value)).utf8)
            } else {
                out.append(contentsOf: value.description.utf8)
            }
        case .text(let text):
            Self.write(text, into: &out)
        case .list(let elements):
            out.append(UInt8(ascii: "["))
            for (index, element) in elements.enumerated() {
                if index > 0 { out.append(UInt8(ascii: ",")) }
                element.write(into: &out)
            }
            out.append(UInt8(ascii: "]"))
        case .object(let members):
            out.append(UInt8(ascii: "{"))
            for (index, member) in members.sorted(by: { $0.key < $1.key }).enumerated() {
                if index > 0 { out.append(UInt8(ascii: ",")) }
                Self.write(member.key, into: &out)
                out.append(UInt8(ascii: ":"))
                member.value.write(into: &out)
            }
            out.append(UInt8(ascii: "}"))
        }
    }

    private static func write(_ text: String, into out: inout [UInt8]) {
        out.append(UInt8(ascii: "\""))
        for byte in text.utf8 {
            switch byte {
            case UInt8(ascii: "\""): out.append(contentsOf: "\\\"".utf8)
            case UInt8(ascii: "\\"): out.append(contentsOf: "\\\\".utf8)
            case UInt8(ascii: "/"): out.append(contentsOf: "\\/".utf8)
            case 0x08: out.append(contentsOf: "\\b".utf8)
            case 0x09: out.append(contentsOf: "\\t".utf8)
            case 0x0A: out.append(contentsOf: "\\n".utf8)
            case 0x0C: out.append(contentsOf: "\\f".utf8)
            case 0x0D: out.append(contentsOf: "\\r".utf8)
            case 0x00...0x1F:
                out.append(contentsOf: "\\u00\(byte < 0x10 ? "0" : "")\(String(byte, radix: 16))".utf8)
            default: out.append(byte)
            }
        }
        out.append(UInt8(ascii: "\""))
    }
}
