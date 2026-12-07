package app.keeberry.kdbx

import java.io.Closeable

/**
 * An unlocked database. [key] lets it be saved without asking for the credentials again: the derived
 * master key of a KDBX 4 database, or the final encryption key of a KDBX 3 one, which its saves keep
 * the master seed for.
 * [groups] lists every group outside the recycle bin in document order, the root group first, and
 * [recycleBin] says whether deleting moves entries there instead of removing them.
 * [binned] holds the entries in the recycle bin, its subgroups included. Each one's [DatabaseEntry.group]
 * names the group restoring it puts it back in. [binnedGroups] are the groups deleted into the bin.
 */
internal class Database(
    val name: String,
    val entries: List<DatabaseEntry>,
    internal val key: KdbxKey? = null,
    val groups: List<DatabaseGroup> = emptyList(),
    val recycleBin: Boolean = true,
    val binned: List<DatabaseEntry> = emptyList(),
    val binnedGroups: List<BinnedGroup> = emptyList(),
) : Closeable {
    val editable: Boolean get() = key != null

    /** Whether the database has a recycle bin to show: one deleting fills, or one with something in it. */
    val showsRecycleBin: Boolean get() = recycleBin || binned.isNotEmpty() || binnedGroups.isNotEmpty()

    /** The root group, which holds every other group and can't be renamed away or deleted. */
    val root: DatabaseGroup? get() = groups.firstOrNull()

    fun group(key: String?): DatabaseGroup? = key?.let { groups.firstOrNull { group -> group.key == it } }

    /** The groups directly in [parent], in document order. */
    fun subgroups(parent: DatabaseGroup): List<DatabaseGroup> = groups.filter { it.parent?.contentEquals(parent.uuid) == true }

    /** The positions in [entries] of the entries directly in [group]. */
    fun entriesIn(group: DatabaseGroup): List<Int> =
        entries.indices.filter { entries[it].groupUuid?.contentEquals(group.uuid) == true }

    /** [group] and every group inside it, at any depth. */
    fun withDescendants(group: DatabaseGroup): Set<String> {
        val found = mutableSetOf(group.key)
        // Document order puts every group after the group it's in.
        groups.forEach { candidate -> if (candidate.parent?.hexString() in found) found.add(candidate.key) }
        return found
    }

    internal fun withKey(key: KdbxKey) = Database(name, entries, key, groups, recycleBin, binned, binnedGroups)

    override fun close() {
        entries.forEach(DatabaseEntry::clear)
        binned.forEach(DatabaseEntry::clear)
        key?.close()
    }
}

/**
 * [uuid] is null only for an entry stored without a valid one, which can't be edited. [group] is the
 * path of the group it's in, and [groupUuid] that group's UUID, if it has a valid one. [attachments]
 * name its files, whose content stays in the file until one is opened. [history] counts its past
 * versions, which also stay in the file until they're asked for. [expires] is when the entry expires,
 * in milliseconds, or null if it doesn't.
 */
internal class DatabaseEntry(
    val group: String,
    val fields: List<DatabaseField>,
    val uuid: ByteArray? = null,
    val groupUuid: ByteArray? = null,
    val attachments: List<DatabaseAttachment> = emptyList(),
    val history: Int = 0,
    val expires: Long? = null,
) {
    val title: String get() = fields.firstOrNull { it.name == "Title" }?.text().orEmpty()

    /** A stable name for the entry across saves, which reorder the list. */
    val key: String? get() = uuid?.hexString()

    /** Whether the entry has expired by [now], in milliseconds. */
    fun expired(now: Long): Boolean = expires?.let { it <= now } == true

    fun clear() = fields.forEach(DatabaseField::clear)
}

/**
 * A group an entry can be put in. [path] names it with its parents; [depth] is 0 for the root group,
 * whose [parent] is null. [entries] counts the entries in it, at any depth. [holdsRecycleBin] says
 * the recycle bin is in it, at any depth, which keeps it from being deleted.
 */
internal class DatabaseGroup(
    val uuid: ByteArray,
    val path: String,
    val depth: Int,
    val name: String = path.substringAfterLast(" / "),
    val parent: ByteArray? = null,
    val entries: Int = 0,
    val holdsRecycleBin: Boolean = false,
) {
    val key: String get() = uuid.hexString()
}

/**
 * A group deleted into the recycle bin, with [entries] in it at any depth. Restoring it puts it back
 * in the group [restoreTo] names, or in the root group when that is empty.
 */
internal class BinnedGroup(val uuid: ByteArray, val name: String, val entries: Int, val restoreTo: String) {
    val key: String get() = uuid.hexString()
}

/**
 * A file attached to an entry. [size] is in bytes, or null when the file only knows it once the
 * attachment is unpacked, as for a compressed KDBX 3 attachment.
 */
internal class DatabaseAttachment(val name: String, val size: Long?)

/**
 * An entry's past versions, oldest first as KeePass stores them, and when the entry itself was last
 * changed. Times are in milliseconds, or null when the file doesn't say.
 */
internal class EntryHistory(val modified: Long?, val versions: List<PastVersion>) {
    fun clear() = versions.forEach { it.entry.clear() }
}

/** One past version of an entry, which [key] names for a change. */
internal class PastVersion(val entry: DatabaseEntry, val modified: Long?, val key: VersionKey)

/**
 * Names a past version by its place in the entry's history and the modification time it was stored
 * with, so a change made after another app changed the history doesn't reach the wrong version.
 */
internal class VersionKey(val index: Int, val stamp: String)

internal class DatabaseField(val name: String, private val bytes: ByteArray, val protected: Boolean) {
    val sensitive: Boolean = protected || name == "Password"

    fun text(): String = bytes.toString(Charsets.UTF_8)

    fun clear() = bytes.fill(0)
}

/**
 * The KDF output of a KDBX 4 database, which combined with a fresh seed encrypts every save, or the
 * final encryption key of a KDBX 3 database, whose saves keep its master seed.
 */
internal class KdbxKey(private val bytes: ByteArray) : Closeable {
    fun copy(): KdbxKey = KdbxKey(bytes.copyOf())

    /** A copy the caller wipes. */
    fun transformed(): ByteArray = bytes.copyOf()

    override fun close() = bytes.fill(0)
}
