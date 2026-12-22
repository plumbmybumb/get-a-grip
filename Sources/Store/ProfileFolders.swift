// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// Where everybody but you is kept: one folder each, holding all that is theirs.
///
/// **The folders ARE the list.** A folder whose card cannot be read is still somebody's
/// training, so it is listed without a name rather than left out. Nothing of this is in the
/// App Group settings: those can come back empty without an error, and an empty list of
/// people would hide a year of somebody's sessions.
struct ProfileFolders {
    let root: URL

    static let standard = ProfileFolders(
        root: .applicationSupportDirectory.appending(path: "Profiles", directoryHint: .isDirectory))

    /// The one small file in each folder.
    struct Card: Codable, Equatable {
        /// nil when the card could not be read and nobody has named them since.
        var name: String?
        var addedAt: Date?
        /// What deletes somebody: whoever carries this goes at the next launch.
        var isDeleted = false
    }

    /// Beside the folders: what you call yourself, and who was on screen last. Losing it
    /// costs a name and one tap.
    struct Notes: Codable, Equatable {
        var ownName: String?
        var lastShown: UUID?
    }

    private static let cardName = "profile.plist"
    private var notesFile: URL { root.appending(path: "notes.plist") }

    func folder(of id: UUID) -> URL {
        root.appending(path: id.uuidString, directoryHint: .isDirectory)
    }

    // MARK: - Who there is

    /// Everybody with a folder, in the order they were added. An EMPTY folder is nobody: a run
    /// killed while adding somebody, or while taking them away, can leave one behind.
    func everybody() -> [(id: UUID, card: Card)] {
        let folders = (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        return folders
            .compactMap { UUID(uuidString: $0.lastPathComponent) }
            .filter { (try? FileManager.default.contentsOfDirectory(atPath: folder(of: $0).path))?.isEmpty != true }
            .map { ($0, card(of: $0)) }
            .sorted {
                let (a, b) = ($0.1.addedAt ?? .distantFuture, $1.1.addedAt ?? .distantFuture)
                return a == b ? $0.0.uuidString < $1.0.uuidString : a < b
            }
    }

    /// An unreadable card is an empty one: no name, and above all no delete mark.
    func card(of id: UUID) -> Card { read(cardFile(of: id)) ?? Card() }

    func write(_ card: Card, of id: UUID) throws { try write(card, to: cardFile(of: id)) }

    func add(name: String) throws -> UUID {
        let id = UUID()
        do {
            try FileManager.default.createDirectory(at: folder(of: id), withIntermediateDirectories: true)
            try write(Card(name: name, addedAt: .now), of: id)
        } catch {
            // Nobody has trained in it: left behind, it would be listed as somebody.
            try? FileManager.default.removeItem(at: folder(of: id))
            throw error
        }
        return id
    }

    /// Takes away whoever carries the mark, and nobody else. Only at launch, before
    /// anybody's database is open. The card goes LAST: killed halfway, the mark is still
    /// there and the next launch carries on.
    func finishDeleting() {
        let files = FileManager.default
        for (id, card) in everybody() where card.isDeleted {
            let folder = folder(of: id)
            do {
                for file in try files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
                where file.lastPathComponent != Self.cardName {
                    try files.removeItem(at: file)
                }
                try files.removeItem(at: folder)
            } catch {
                continue
            }
        }
    }

    // MARK: - Notes

    func notes() -> Notes { read(notesFile) ?? Notes() }

    func write(_ notes: Notes) throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try write(notes, to: notesFile)
    }

    // MARK: - Files

    private func cardFile(of id: UUID) -> URL { folder(of: id).appending(path: Self.cardName) }

    private func read<Value: Decodable>(_ file: URL) -> Value? {
        (try? Data(contentsOf: file)).flatMap { try? PropertyListDecoder().decode(Value.self, from: $0) }
    }

    /// Whole and atomically: a card is either the old one or the new one.
    private func write(_ value: some Encodable, to file: URL) throws {
        try PropertyListEncoder().encode(value).write(to: file, options: .atomic)
    }
}
