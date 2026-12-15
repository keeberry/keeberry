package app.keeberry.kdbx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.ChaCha20ParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KdbxSaverTest {
    // The JVM names the initial counter explicitly. Android Conscrypt starts at zero.
    private val jvmChaCha = { key: ByteArray, nonce: ByteArray ->
        Cipher.getInstance("ChaCha20").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), ChaCha20ParameterSpec(nonce, 0))
        }
    }

    private val reader = KdbxReader(chaCha20 = jvmChaCha)
    private val saver = KdbxSaver(chaCha20 = jvmChaCha, now = { 1_700_000_000_000L })

    private val modern = listOf("modern-argon2id.kdbx", "modern-argon2d-chacha.kdbx", "modern-aes-kdf.kdbx",
        "modern-twofish.kdbx")

    @Test
    fun keepsAKeyForKdbx3AndKdbx4Databases() {
        open("modern-argon2id.kdbx").use { assertTrue(it.editable) }
        open("password.kdbx").use { assertTrue(it.editable) }
    }

    @Test
    fun savesKdbx3DatabasesAsKdbx31ThatTheCredentialsStillOpen() {
        val original = bytes("password.kdbx")
        open("password.kdbx").use { database ->
            val entry = database.entries.single()
            val saved = saver.save(original, database.key!!, entry.uuid, fields("Edited", "kdbx3-user", "kdbx3-password"))
            val before = header(original)
            val after = header(saved.bytes)
            assertEquals(listOf(3, 1), listOf(after.major, after.minor))
            assertArrayEquals(before.cipherId, after.cipherId)
            assertEquals(before.legacyRounds, after.legacyRounds)
            assertArrayEquals(before.legacyTransformSeed, after.legacyTransformSeed)
            // The master seed stays, so the kept key opens it; everything random about a save is new.
            assertArrayEquals(before.masterSeed, after.masterSeed)
            assertFalse(before.iv.contentEquals(after.iv))
            assertFalse(before.legacyStartBytes.contentEquals(after.legacyStartBytes))
            assertFalse(before.legacyStreamKey.contentEquals(after.legacyStreamKey))
            // Any KeePass app opens it with the password, and the reader checks the header hash.
            reader.open(saved.bytes.inputStream(), password()).use { reopened ->
                val edited = reopened.entries.single()
                assertEquals("Edited", edited.title)
                assertEquals("kdbx3-password", edited.field("Password").text())
                assertTrue(edited.field("Password").protected)
                assertTrue(reopened.editable)
            }
            saver.open(saved.bytes, database.key).close()
            // KDBX 3 times are ISO 8601 text, which is what KeePass reads in this version.
            val document = document(saved.bytes, database.key)
            val times = entries(document.root).single().child("Times")!!
            assertEquals("2023-11-14T22:13:20Z", times.child("LastModificationTime")!!.text)
            assertEquals(
                Base64.getEncoder().encodeToString(sha256(after.encoded)),
                document.root.child("Meta")!!.child("HeaderHash")!!.text,
            )
            document.clear()
        }
    }

    @Test
    fun savesKdbx3DatabasesWithAKeyFile() {
        val original = bytes("key-only.kdbx")
        keyFile().use { key ->
            reader.open(original.inputStream(), null, key).use { database ->
                val deleted = saver.delete(original, database.key!!, database.entries.single().uuid!!, Deletion.TO_BIN)
                keyFile().use { again ->
                    reader.open(deleted.inputStream(), null, again).use { reopened ->
                        assertTrue(reopened.entries.isEmpty())
                        assertEquals(1, reopened.binned.size)
                    }
                }
            }
        }
    }

    @Test
    fun savesAKdbx3YubiKeyDatabaseWithoutAskingTheKeyAgain() {
        val original = bytes("yubikey-legacy.kdbx")
        reader.open(original.inputStream(), null, null, ::legacyYubiKey).use { database ->
            val saved = saver.save(original, database.key!!, null, fields("Added", "", "secret"))
            var asked = 0
            reader.open(saved.bytes.inputStream(), null, null) { challenge ->
                asked++
                legacyYubiKey(challenge)
            }.use { reopened -> assertTrue(reopened.entries.any { entry -> entry.title == "Added" }) }
            assertEquals(1, asked)
        }
    }

    @Test
    fun changesTheMasterKeyOfAKdbx3DatabaseAndKeepsItKdbx3() {
        val original = bytes("password.kdbx")
        open("password.kdbx").use { database ->
            val rekeyed = saver.changeKey(original, database.key!!, "changed".toCharArray())
            val before = header(original)
            val after = header(rekeyed.bytes)
            assertEquals(3, after.major)
            assertFalse(before.masterSeed.contentEquals(after.masterSeed))
            assertFalse(before.legacyTransformSeed.contentEquals(after.legacyTransformSeed))
            assertEquals(before.legacyRounds, after.legacyRounds)
            reader.open(rekeyed.bytes.inputStream(), "changed".toCharArray()).use { assertSampleTitle(it) }
            val old = assertThrows(KdbxException::class.java) { reader.open(rekeyed.bytes.inputStream(), password()).close() }
            assertEquals(KdbxFailure.CREDENTIALS, old.failure)
            // The new key saves it from here on, and a YubiKey can be added to it.
            saver.save(rekeyed.bytes, rekeyed.key, null, fields("After", "", "")).bytes.let { saved ->
                reader.open(saved.inputStream(), "changed".toCharArray()).use { assertTrue(it.entries.any { entry -> entry.title == "After" }) }
            }
            val withKey = saver.changeKey(original, database.key, "both".toCharArray(), null, ::legacyYubiKey)
            reader.open(withKey.bytes.inputStream(), "both".toCharArray(), null, ::legacyYubiKey).use { assertSampleTitle(it) }
        }
    }

    @Test
    fun editsAnEntryAcrossCiphersAndKdfsAndTheCredentialsStillOpenIt() {
        for (file in modern) {
            val original = bytes(file)
            open(file).use { database ->
                val entry = database.entries.first()
                val saved = saver.save(original, database.key!!, entry.uuid, fields("Sample entry", "new-user", "new-password"))
                assertArrayEquals(entry.uuid, saved.uuid)
                // The settings stay, the seed and IV are new.
                val before = header(original)
                val after = header(saved.bytes)
                assertArrayEquals(before.cipherId, after.cipherId)
                assertArrayEquals(before.kdfParameters, after.kdfParameters)
                assertEquals(before.compression, after.compression)
                assertFalse(before.masterSeed.contentEquals(after.masterSeed))
                assertFalse(before.iv.contentEquals(after.iv))
                // The password alone still opens it, so other KeePass apps do too.
                reader.open(saved.bytes.inputStream(), password()).use { reopened ->
                    assertEquals(file, listOf("Sample entry", "Second entry"), reopened.entries.map { it.title })
                    val edited = reopened.entries.first()
                    assertEquals("new-user", edited.field("UserName").text())
                    assertEquals("new-password", edited.field("Password").text())
                    assertTrue(edited.field("Password").protected)
                    assertEquals("Fixture group", edited.group)
                    // The entry after it still decrypts, so the inner stream stayed in step.
                    assertEquals("second-password", reopened.entries.last().field("Password").text())
                }
            }
        }
    }

    @Test
    fun keepsThePreviousVersionInTheHistoryAndEverythingElseAsItWas() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val entry = database.entries.first()
            val saved = saver.save(original, database.key!!, entry.uuid, fields("Renamed", "fixture-user", "changed"))
            val before = document(original, database.key)
            val after = document(saved.bytes, database.key)
            assertTrue(same(before.root.child("Meta")!!, after.root.child("Meta")!!))
            val oldEntry = entries(before.root).first()
            val newEntry = entries(after.root).first()
            val history = newEntry.child("History")!!.children
            val previous = history.last()
            val withoutHistory = oldEntry.deepCopy().apply { children.removeAll { it.name == "History" } }
            assertTrue(same(withoutHistory, previous))
            assertEquals(oldEntry.child("History")?.children.orEmpty().size + 1, history.size)
            // Every other entry is untouched.
            assertTrue(same(entries(before.root)[1], entries(after.root)[1]))
            before.clear()
            after.clear()
        }
    }

    @Test
    fun addsAnEntryToTheRootGroup() {
        val original = bytes("modern-aes-kdf.kdbx")
        open("modern-aes-kdf.kdbx").use { database ->
            val fields = fields("Bank", "me", "pa&ss<word>") + EntryField("PIN", "1234".toByteArray(), protected = true)
            val saved = saver.save(original, database.key!!, null, fields)
            saver.open(saved.bytes, database.key).use { reopened ->
                assertTrue(reopened.editable)
                val added = reopened.entries.single { it.uuid.contentEquals(saved.uuid) }
                assertEquals("Bank", added.title)
                assertEquals("pa&ss<word>", added.field("Password").text())
                assertEquals("1234", added.field("PIN").text())
                assertTrue(added.field("PIN").sensitive)
                assertEquals(3, reopened.entries.size)
            }
        }
    }

    @Test
    fun keepsTheLineEndingsOfValuesAsTyped() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val notes = "first\r\nsecond\nthird\ttab"
            val fields = fields("Notes", "", "").map {
                if (it.name == "Notes") EntryField("Notes", notes.toByteArray(), false) else it
            }
            val saved = saver.save(original, database.key!!, null, fields)
            saver.open(saved.bytes, database.key).use { reopened ->
                val added = reopened.entries.single { it.uuid.contentEquals(saved.uuid) }
                assertEquals(notes, added.field("Notes").text())
            }
        }
    }

    @Test
    fun anEditKeepsWhatAnotherAppChangedSinceInTheFieldsItLeftAlone() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val key = database.key!!
            val entry = database.entries.first()
            val base = entry.entryFields()
            // After the edit began, another app changes the password and adds a field.
            val elsewhere = saver.save(
                original, key, entry.uuid,
                base.setting("Password", "changed-elsewhere") + EntryField("PIN", "1234".toByteArray(), true),
            ).bytes
            val saved = saver.save(elsewhere, key, entry.uuid, base.setting("Notes", "edited notes"), base = base)
            saver.open(saved.bytes, key).use { reopened ->
                val after = reopened.entries.single { it.uuid.contentEquals(entry.uuid) }
                assertEquals("changed-elsewhere", after.field("Password").text())
                assertTrue(after.field("Password").protected)
                assertEquals("edited notes", after.field("Notes").text())
                assertEquals("1234", after.field("PIN").text())
                assertEquals("fixture-user", after.field("UserName").text())
                // The fields the save reports, which the app checks the file against, are what it holds.
                assertEquals(
                    after.fields.map { Triple(it.name, it.text(), it.protected) },
                    saved.fields.map { Triple(it.name, it.value.toString(Charsets.UTF_8), it.protected) },
                )
            }
        }
    }

    @Test
    fun refusesAnEditOfAFieldAnotherAppChangedSinceToAnotherValue() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val key = database.key!!
            val entry = database.entries.first()
            val base = entry.entryFields()
            val elsewhere = saver.save(original, key, entry.uuid, base.setting("Password", "changed-elsewhere")).bytes
            assertThrows(EntryChangedException::class.java) {
                saver.save(elsewhere, key, entry.uuid, base.setting("Password", "changed-here"), base = base)
            }
            // The same change made in both places is no conflict.
            val edited = base.setting("Password", "changed-elsewhere").setting("Notes", "edited notes")
            val saved = saver.save(elsewhere, key, entry.uuid, edited, base = base)
            saver.open(saved.bytes, key).use { reopened ->
                val after = reopened.entries.single { it.uuid.contentEquals(entry.uuid) }
                assertEquals("changed-elsewhere", after.field("Password").text())
                assertEquals("edited notes", after.field("Notes").text())
            }
        }
    }

    @Test
    fun anEditRemovesTheFieldsItRemovedAndLeavesOutThoseRemovedElsewhere() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val key = database.key!!
            val uuid = database.entries.first().uuid!!
            val start = database.entries.first().entryFields() +
                EntryField("PIN", "1234".toByteArray(), true) + EntryField("Extra", "kept?".toByteArray(), false)
            val withBoth = saver.save(original, key, uuid, start).bytes
            saver.open(withBoth, key).use { opened ->
                val base = opened.entries.single { it.uuid.contentEquals(uuid) }.entryFields()
                // Another app removes one field, then an edit that began before removes the other.
                val elsewhere = saver.save(withBoth, key, uuid, base.filter { it.name != "Extra" }).bytes
                val saved = saver.save(elsewhere, key, uuid, base.filter { it.name != "PIN" }, base = base)
                saver.open(saved.bytes, key).use { reopened ->
                    assertEquals(
                        base.map { it.name }.filter { it != "PIN" && it != "Extra" },
                        reopened.entries.single { it.uuid.contentEquals(uuid) }.fields.map { it.name },
                    )
                }
                // A field changed elsewhere since isn't removed.
                val changed = saver.save(withBoth, key, uuid, base.setting("PIN", "5678")).bytes
                assertThrows(EntryChangedException::class.java) {
                    saver.save(changed, key, uuid, base.filter { it.name != "PIN" }, base = base)
                }
            }
        }
    }

    @Test
    fun savesAYubiKeyDatabaseWithoutAskingTheKeyAgain() {
        val original = bytes("yubikey-modern.kdbx")
        val database = reader.open(original.inputStream(), password(), modernKeyFile(), ::modernYubiKey)
        database.use {
            val saved = saver.save(original, it.key!!, null, fields("Added", "", "secret"))
            var asked = 0
            reader.open(saved.bytes.inputStream(), password(), modernKeyFile()) { challenge ->
                asked++
                modernYubiKey(challenge)
            }.use { reopened -> assertTrue(reopened.entries.any { entry -> entry.title == "Added" }) }
            assertEquals(1, asked)
        }
    }

    @Test
    fun refusesAFileWhoseCredentialsChangedSinceTheUnlock() {
        open("modern-argon2id.kdbx").use { database ->
            val other = bytes("modern-aes-kdf.kdbx")
            val error = assertThrows(KdbxException::class.java) {
                saver.save(other, database.key!!, null, fields("x", "", ""))
            }
            assertEquals(KdbxFailure.CREDENTIALS, error.failure)
        }
    }

    @Test
    fun reportsAnEntryDeletedSinceTheUnlock() {
        open("modern-argon2id.kdbx").use { database ->
            assertThrows(EntryMissingException::class.java) {
                saver.save(bytes("modern-argon2id.kdbx"), database.key!!, ByteArray(16) { 7 }, fields("x", "", ""))
            }
        }
    }

    @Test
    fun closingTheDatabaseWipesItsKey() {
        for (file in listOf("modern-argon2id.kdbx", "password.kdbx")) {
            val database = open(file)
            val key = database.key!!
            database.close()
            assertTrue(file, key.transformed().all { it == 0.toByte() })
        }
    }

    @Test
    fun listsTheGroupsOutsideTheRecycleBin() {
        val original = withSubgroup(bytes("modern-argon2id.kdbx"))
        reader.open(original.inputStream(), password()).use { database ->
            assertEquals(listOf("Fixture group", "Fixture group / Banking"), database.groups.map { it.path })
            assertEquals(listOf(0, 1), database.groups.map { it.depth })
            // Once the recycle bin exists, it and what's in it stay out of the list.
            val deleted = saver.delete(original, database.key!!, database.entries.first().uuid!!, Deletion.TO_BIN)
            saver.open(deleted, database.key).use { reopened ->
                assertEquals(database.groups.map { it.path }, reopened.groups.map { it.path })
            }
        }
    }

    @Test
    fun addsAnEntryToTheChosenGroup() {
        val original = withSubgroup(bytes("modern-argon2id.kdbx"))
        reader.open(original.inputStream(), password()).use { database ->
            val banking = database.groups.single { it.depth == 1 }
            val saved = saver.save(original, database.key!!, null, fields("Bank", "me", "pin"), banking.uuid)
            saver.open(saved.bytes, database.key).use { reopened ->
                assertEquals("Fixture group / Banking", reopened.entries.single { it.uuid.contentEquals(saved.uuid) }.group)
            }
            assertThrows(GroupMissingException::class.java) {
                saver.save(original, database.key, null, fields("x", "", ""), ByteArray(16) { 9 })
            }
        }
    }

    @Test
    fun deletingMovesTheEntryToTheRecycleBin() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val (first, second) = database.entries
            val once = saver.delete(original, database.key!!, first.uuid!!, Deletion.TO_BIN)
            val twice = saver.delete(once, database.key, second.uuid!!, Deletion.TO_BIN)
            saver.open(twice, database.key).use { assertTrue(it.entries.isEmpty()) }
            val document = document(twice, database.key)
            val binUuid = decodeBase64(document.root.child("Meta")!!.child("RecycleBinUUID")!!.text!!)
            val bins = groups(document.root).filter { it.child("Name")?.text == "Recycle Bin" }
            // The second delete found the bin the first one made.
            assertEquals(1, bins.size)
            assertArrayEquals(binUuid, decodeBase64(bins.single().child("UUID")!!.text!!))
            val binned = bins.single().childrenNamed("Entry").map { decodeBase64(it.child("UUID")!!.text!!) }
            assertEquals(2, binned.size)
            assertTrue(binned.any { it.contentEquals(first.uuid) } && binned.any { it.contentEquals(second.uuid) })
            // Binned entries keep their values, so they can be restored.
            val password = bins.single().childrenNamed("Entry").first { decodeBase64(it.child("UUID")!!.text!!).contentEquals(first.uuid) }
                .childrenNamed("String").single { it.child("Key")?.text == "Password" }.child("Value")!!.secret!!
            assertEquals(first.field("Password").text(), password.toString(Charsets.UTF_8))
            assertNull(document.root.child("Root")!!.child("DeletedObjects")?.children?.firstOrNull())
            document.clear()
        }
    }

    @Test
    fun deletingUsesTheRecycleBinTheDatabaseHas() {
        // Made by KeePassXC, with a recycle bin that already holds entries and a group.
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            assertEquals(listOf("Passwords", "Passwords / Work"), database.groups.map { it.path })
            val live = database.entries.single { it.title == "Live entry" }
            val deleted = saver.delete(original, database.key!!, live.uuid!!, Deletion.TO_BIN)
            saver.open(deleted, database.key).use { reopened ->
                assertEquals(listOf("Work entry"), reopened.entries.map { it.title })
                assertEquals(database.groups.map { it.path }, reopened.groups.map { it.path })
            }
            val before = document(original, database.key)
            val after = document(deleted, database.key)
            val bins = groups(after.root).filter { it.child("Name")?.text == "Recycle Bin" }
            assertEquals(1, bins.size)
            assertEquals(groups(before.root).size, groups(after.root).size)
            assertTrue(bins.single().childrenNamed("Entry").any { decodeBase64(it.child("UUID")!!.text!!).contentEquals(live.uuid) })
            assertTrue(same(before.root.child("Meta")!!, after.root.child("Meta")!!))
            before.clear()
            after.clear()
        }
    }

    @Test
    fun deletingForGoodWithTheRecycleBinOff() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val off = rewrite(original, database.key!!) { document ->
                val meta = document.root.child("Meta")!!
                (meta.child("RecycleBinEnabled") ?: meta.add("RecycleBinEnabled")).text = "False"
            }
            val uuid = database.entries.first().uuid!!
            reader.open(off.inputStream(), password()).use { assertFalse(it.recycleBin) }
            val deleted = saver.delete(off, database.key, uuid, Deletion.FOR_GOOD)
            val document = document(deleted, database.key)
            assertEquals(1, entries(document.root).size)
            assertTrue(groups(document.root).none { it.child("Name")?.text == "Recycle Bin" })
            val record = document.root.child("Root")!!.child("DeletedObjects")!!.childrenNamed("DeletedObject").single()
            assertArrayEquals(uuid, decodeBase64(record.child("UUID")!!.text!!))
            assertEquals(kdbxTime(1_700_000_000_000L), record.child("DeletionTime")!!.text)
            document.clear()
            assertThrows(EntryMissingException::class.java) { saver.delete(deleted, database.key, uuid, Deletion.FOR_GOOD) }
        }
    }

    @Test
    fun restoresAnEntryToTheGroupItWasDeletedFrom() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val work = database.entries.single { it.title == "Work entry" }
            val deleted = saver.delete(original, database.key!!, work.uuid!!, Deletion.TO_BIN)
            saver.open(deleted, database.key).use { binned ->
                assertEquals("Passwords / Work", binned.binned.single { it.title == "Work entry" }.group)
            }
            val before = document(deleted, database.key)
            val binUuid = decodeBase64(before.root.child("Meta")!!.child("RecycleBinUUID")!!.text!!)
            before.clear()
            val restored = saver.restore(deleted, database.key, work.uuid)
            saver.open(restored, database.key).use { reopened ->
                val entry = reopened.entries.single { it.uuid.contentEquals(work.uuid) }
                assertEquals("Passwords / Work", entry.group)
                assertEquals("work-user", entry.field("UserName").text())
                assertTrue(reopened.binned.none { it.uuid.contentEquals(work.uuid) })
                assertEquals(database.binned.size, reopened.binned.size)
            }
            // As KeePass moves entries, the restored one notes it came from the bin.
            val document = document(restored, database.key)
            val node = entries(document.root).single { decodeBase64(it.child("UUID")!!.text!!).contentEquals(work.uuid) }
            assertArrayEquals(binUuid, decodeBase64(node.child("PreviousParentGroup")!!.text!!))
            assertEquals(kdbxTime(1_700_000_000_000L), node.child("Times")!!.child("LocationChanged")!!.text)
            document.clear()
        }
    }

    @Test
    fun restoresAnEntryOfADeletedGroupToTheRootGroup() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val old = database.binned.single { it.title == "Old entry" }
            val restored = saver.restore(original, database.key!!, old.uuid!!)
            saver.open(restored, database.key).use { reopened ->
                assertEquals("Passwords", reopened.entries.single { it.uuid.contentEquals(old.uuid) }.group)
                assertEquals(listOf("Deleted entry"), reopened.binned.map { it.title })
                // The deleted group stays in the bin.
                assertEquals(database.groups.map { it.path }, reopened.groups.map { it.path })
            }
        }
    }

    @Test
    fun restoringAnEntryOutsideTheBinReportsItMissing() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val live = database.entries.single { it.title == "Live entry" }
            assertThrows(EntryMissingException::class.java) { saver.restore(original, database.key!!, live.uuid!!) }
        }
        open("modern-argon2id.kdbx").use { database ->
            // No recycle bin at all.
            assertThrows(EntryMissingException::class.java) {
                saver.restore(bytes("modern-argon2id.kdbx"), database.key!!, database.entries.first().uuid!!)
            }
        }
    }

    @Test
    fun kdbx40RestoresToTheRootGroupWithoutRecordingWhere() {
        val original = withSubgroup(bytes("modern-aes-kdf.kdbx"), "modern-aes-kdf.kdbx")
        reader.open(original.inputStream(), password()).use { database ->
            assertEquals(0, header(original).minor)
            val banking = database.groups.single { it.depth == 1 }
            val added = saver.save(original, database.key!!, null, fields("Bank", "me", "pin"), banking.uuid)
            val deleted = saver.delete(added.bytes, database.key, added.uuid, Deletion.TO_BIN)
            val document = document(deleted, database.key)
            // PreviousParentGroup is new in KDBX 4.1, so a 4.0 file doesn't get it.
            assertTrue(entries(document.root).none { it.child("PreviousParentGroup") != null })
            document.clear()
            val restored = saver.restore(deleted, database.key, added.uuid)
            saver.open(restored, database.key).use { reopened ->
                assertEquals("Fixture group", reopened.entries.single { it.uuid.contentEquals(added.uuid) }.group)
                assertTrue(reopened.binned.isEmpty())
            }
        }
    }

    @Test
    fun deletingFromTheBinDeletesForGood() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val binned = database.binned.single { it.title == "Deleted entry" }
            val deleted = saver.delete(original, database.key!!, binned.uuid!!, Deletion.FROM_BIN)
            saver.open(deleted, database.key).use { reopened ->
                assertEquals(listOf("Old entry"), reopened.binned.map { it.title })
                assertEquals(database.entries.size, reopened.entries.size)
            }
            val document = document(deleted, database.key)
            val record = document.root.child("Root")!!.child("DeletedObjects")!!.childrenNamed("DeletedObject").last()
            assertArrayEquals(binned.uuid, decodeBase64(record.child("UUID")!!.text!!))
            document.clear()
        }
    }

    @Test
    fun anEntryMovedToTheBinElsewhereStaysThereWhenMovedToTheBinAgain() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val key = database.key!!
            val live = database.entries.single { it.title == "Live entry" }
            val work = database.entries.single { it.title == "Work entry" }
            val workGroup = database.groups.single { it.path == "Passwords / Work" }
            // After the list was shown, another app moves one entry to the bin, and the other's group.
            val elsewhere = saver.edit(saver.delete(original, key, live.uuid!!, Deletion.TO_BIN), key) { deleteGroup(it, workGroup.uuid) }
            for (entry in listOf(live, work)) {
                val deleted = saver.delete(elsewhere, key, entry.uuid!!, Deletion.TO_BIN)
                saver.open(deleted, key).use { reopened ->
                    val binned = reopened.binned.single { it.uuid.contentEquals(entry.uuid) }
                    assertEquals(entry.fields.map { it.name to it.text() }, binned.fields.map { it.name to it.text() })
                    assertTrue(Deletion.TO_BIN.isDoneIn(reopened, entry.uuid))
                }
                val document = document(deleted, key)
                val records = document.root.child("Root")!!.child("DeletedObjects")?.childrenNamed("DeletedObject").orEmpty()
                assertTrue(records.none { decodeBase64(it.child("UUID")!!.text!!).contentEquals(entry.uuid) })
                document.clear()
            }
        }
    }

    @Test
    fun refusesToMoveAnEntryToARecycleBinTurnedOffElsewhere() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            val off = rewrite(original, database.key!!) { document ->
                val meta = document.root.child("Meta")!!
                (meta.child("RecycleBinEnabled") ?: meta.add("RecycleBinEnabled")).text = "False"
            }
            assertThrows(RecycleBinOffException::class.java) {
                saver.delete(off, database.key, database.entries.first().uuid!!, Deletion.TO_BIN)
            }
        }
    }

    @Test
    fun aDeleteForGoodUsesARecycleBinTurnedOnElsewhere() {
        val original = bytes("modern-argon2id.kdbx")
        open("modern-argon2id.kdbx").use { database ->
            // The list showed no recycle bin, and the file uses one now.
            val uuid = database.entries.first().uuid!!
            saver.open(saver.delete(original, database.key!!, uuid, Deletion.FOR_GOOD), database.key).use { reopened ->
                assertTrue(reopened.binned.any { it.uuid.contentEquals(uuid) })
                assertTrue(Deletion.FOR_GOOD.isDoneIn(reopened, uuid))
            }
        }
    }

    @Test
    fun deletingFromTheBinAnEntryRestoredElsewhereReportsItGone() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val binned = database.binned.single { it.title == "Deleted entry" }
            val restored = saver.restore(original, database.key!!, binned.uuid!!)
            assertThrows(EntryMissingException::class.java) { saver.delete(restored, database.key, binned.uuid, Deletion.FROM_BIN) }
        }
    }

    @Test
    fun aMoveToTheBinCountsAsDoneOnlyWithTheEntryInTheBin() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val key = database.key!!
            val live = database.entries.single { it.title == "Live entry" }.uuid!!
            val binned = database.binned.single { it.title == "Deleted entry" }.uuid!!
            // Deleted for good, it's gone from the list but isn't where a move to the bin puts it.
            saver.open(saver.delete(original, key, binned, Deletion.FROM_BIN), key).use { reopened ->
                assertFalse(Deletion.TO_BIN.isDoneIn(reopened, binned))
                assertTrue(Deletion.FROM_BIN.isDoneIn(reopened, binned))
                assertTrue(Deletion.FOR_GOOD.isDoneIn(reopened, binned))
            }
            assertTrue(Deletion.TO_BIN.isDoneIn(database, binned))
            assertFalse(Deletion.FROM_BIN.isDoneIn(database, binned))
            for (deletion in Deletion.entries) assertFalse(deletion.isDoneIn(database, live))
        }
    }

    @Test
    fun emptiesTheRecycleBinForGood() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val expected = database.binned.map { it.uuid!!.hexString() }
            val emptied = saver.emptyBin(original, database.key!!, expected)
            saver.open(emptied, database.key).use { reopened ->
                assertTrue(reopened.binned.isEmpty())
                assertEquals(database.entries.map { it.title }, reopened.entries.map { it.title })
                assertEquals(database.groups.map { it.path }, reopened.groups.map { it.path })
            }
            val before = document(original, database.key)
            val after = document(emptied, database.key)
            // The bin itself stays, empty, and Meta still names it.
            val bin = groups(after.root).single { it.child("Name")?.text == "Recycle Bin" }
            assertTrue(bin.children.none { it.name == "Entry" || it.name == "Group" })
            assertTrue(same(before.root.child("Meta")!!, after.root.child("Meta")!!))
            // Both entries and the deleted "Old" group are listed, so a sync doesn't bring them back.
            val oldGroup = groups(before.root).single { it.child("Name")?.text == "Old" }.child("UUID")!!.text!!
            val records = after.root.child("Root")!!.child("DeletedObjects")!!.childrenNamed("DeletedObject")
                .map { it.child("UUID")!!.text!! }
            val listed = records.map { decodeBase64(it).hexString() }
            assertTrue(listed.containsAll(expected))
            assertTrue(oldGroup in records)
            assertEquals(groups(before.root).size - 1, groups(after.root).size)
            before.clear()
            after.clear()
        }
    }

    @Test
    fun refusesToEmptyABinThatChangedSinceTheUnlock() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val expected = database.binned.map { it.uuid!!.hexString() }
            // Another app deleted an entry the user hasn't seen in the bin.
            val elsewhere = saver.delete(original, database.key!!, database.entries.first().uuid!!, Deletion.TO_BIN)
            assertThrows(BinChangedException::class.java) { saver.emptyBin(elsewhere, database.key, expected) }
            // Emptied elsewhere already counts as changed too.
            val emptied = saver.emptyBin(original, database.key, expected)
            assertThrows(BinChangedException::class.java) { saver.emptyBin(emptied, database.key, expected) }
        }
    }

    /** Adds a group named Banking inside the root group of [file]. */
    @Test
    fun changesTheMasterKeyAcrossCiphersAndKdfsAndKeepsEverythingElse() {
        val keyFile = ByteArray(32) { (it + 7).toByte() }
        for (file in modern) {
            val original = bytes(file)
            open(file).use { database ->
                val rekeyed = saver.changeKey(
                    original, database.key!!, "new-password".toCharArray(), { keyFile.inputStream() }, ::modernYubiKey,
                )
                val before = header(original)
                val after = header(rekeyed.bytes)
                assertArrayEquals(before.cipherId, after.cipherId)
                assertEquals(before.compression, after.compression)
                assertFalse(before.masterSeed.contentEquals(after.masterSeed))
                // The KDF settings stay, apart from a new salt.
                val salt = saltRange(before.kdfParameters)
                assertEquals(salt, saltRange(after.kdfParameters))
                assertEquals(32, salt.last - salt.first + 1)
                for (index in before.kdfParameters.indices) {
                    if (index !in salt) assertEquals(file, before.kdfParameters[index], after.kdfParameters[index])
                }
                assertFalse(before.kdfParameters.sliceArray(salt).contentEquals(after.kdfParameters.sliceArray(salt)))

                // The new credentials open it with a full key derivation, as another KeePass app would.
                reader.open(rekeyed.bytes.inputStream(), "new-password".toCharArray(), keyFile.inputStream(), ::modernYubiKey)
                    .use { reopened ->
                        assertEquals(file, listOf("Sample entry", "Second entry"), reopened.entries.map { it.title })
                        assertEquals("second-password", reopened.entries.last().field("Password").text())
                    }
                val old = assertThrows(KdbxException::class.java) { reader.open(rekeyed.bytes.inputStream(), password()).close() }
                assertEquals(KdbxFailure.CREDENTIALS, old.failure)

                // Apart from when the master key changed, the document is as it was.
                val was = document(original, database.key!!)
                val now = document(rekeyed.bytes, rekeyed.key)
                val changed = now.root.child("Meta")!!.child("MasterKeyChanged")!!
                assertEquals(kdbxTime(1_700_000_000_000L), changed.text)
                // A document without the time gets it added.
                val previous = was.root.child("Meta")!!.child("MasterKeyChanged")
                if (previous != null) changed.text = previous.text else now.root.child("Meta")!!.children.remove(changed)
                assertTrue(file, same(was.root, now.root))
                assertEquals(was.binaries.map { it.toList() }, now.binaries.map { it.toList() })
            }
        }
    }

    @Test
    fun changesToAKeyWithoutAPasswordAndBack() {
        val keyFile = ByteArray(32) { (it + 7).toByte() }
        open("modern-argon2id.kdbx").use { database ->
            val keyOnly = saver.changeKey(bytes("modern-argon2id.kdbx"), database.key!!, null, { keyFile.inputStream() })
            reader.open(keyOnly.bytes.inputStream(), null, keyFile.inputStream()).use { assertEquals(2, it.entries.size) }
            val back = saver.changeKey(keyOnly.bytes, keyOnly.key, password())
            reader.open(back.bytes.inputStream(), password()).use { assertEquals(2, it.entries.size) }
            // The key the file was opened with has to still fit it.
            val stale = assertThrows(KdbxException::class.java) { saver.changeKey(back.bytes, keyOnly.key, password()) }
            assertEquals(KdbxFailure.CREDENTIALS, stale.failure)
            assertThrows(IllegalArgumentException::class.java) { saver.changeKey(back.bytes, back.key, null) }
        }
    }

    @Test
    fun aSaveLeavesOutWhatFollowedTheDatabaseInItsFile() {
        val original = bytes("modern-argon2id.kdbx")
        val followed = original + ByteArray(100_000) { (it * 7).toByte() }
        reader.open(followed.inputStream(), password()).use { database ->
            val saved = saver.save(followed, database.key!!, database.entries.first().uuid, fields("Edited", "user", "password"))
            assertTrue(saved.bytes.size < 10_000)
            reader.open(saved.bytes.inputStream(), password()).use { assertEquals("Edited", it.entries.first().title) }
        }
    }

    @Test
    fun refusesADatabaseAsTheNewKeyFileBeforeDerivingTheKey() {
        // The database itself, which the save would change at once, as KDBX 4 and KDBX 3, and any other.
        val cases = listOf(
            "modern-argon2id.kdbx" to "modern-argon2id.kdbx",
            "password.kdbx" to "password.kdbx",
            "modern-argon2id.kdbx" to "password.kdbx",
        )
        for ((file, keyFile) in cases) {
            val stages = mutableListOf<KdbxStage>()
            val watched = KdbxSaver(chaCha20 = jvmChaCha, onStage = { stages += it })
            open(file).use { database ->
                assertThrows(file, DatabaseAsKeyFileException::class.java) {
                    watched.changeKey(bytes(file), database.key!!, password(), { bytes(keyFile).inputStream() })
                }
            }
            assertTrue(file, stages.none { it is KdbxStage.DerivingKey })
        }
        // Any other key file is opened once, so what was checked is what the key comes from, and
        // the bytes read for the check still count: the new key opens the file.
        val keyFile = ByteArray(32) { (it + 7).toByte() }
        var opens = 0
        open("modern-argon2id.kdbx").use { database ->
            val rekeyed = saver.changeKey(bytes("modern-argon2id.kdbx"), database.key!!, null, { opens++; keyFile.inputStream() })
            reader.open(rekeyed.bytes.inputStream(), null, keyFile.inputStream()).use { assertEquals(2, it.entries.size) }
        }
        assertEquals(1, opens)
    }

    /** Where the salt "S" sits in encoded KDF parameters. */
    @Test
    fun readsTheGroupTreeWithItsEntriesAndTheGroupsInTheBin() {
        open("recycle-bin.kdbx").use { database ->
            val (passwords, work) = database.groups
            assertNull(passwords.parent)
            assertArrayEquals(passwords.uuid, work.parent)
            assertEquals("Work", work.name)
            assertEquals(listOf(work.key), database.subgroups(passwords).map { it.key })
            assertEquals(listOf("Live entry"), database.entriesIn(passwords).map { database.entries[it].title })
            assertEquals(listOf("Work entry"), database.entriesIn(work).map { database.entries[it].title })
            assertEquals(2, passwords.entries)
            assertEquals(setOf(passwords.key, work.key), database.withDescendants(passwords))
            // KeePassXC's bin in this file already holds a deleted group.
            assertTrue(database.binnedGroups.isNotEmpty())
        }
    }

    @Test
    fun addsRenamesAndMovesGroups() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val (passwords, work) = database.groups
            val banking = ByteArray(16) { 7 }
            val added = saver.edit(original, database.key!!) { addGroup(it, passwords.uuid, banking, "Banking") }
            val renamed = saver.edit(added, database.key) { renameGroup(it, banking, "Bank") }
            val moved = saver.edit(renamed, database.key) { moveGroup(it, work.uuid, banking) }
            saver.open(moved, database.key).use { reopened ->
                assertEquals(listOf("Passwords", "Passwords / Bank", "Passwords / Bank / Work"), reopened.groups.map { it.path })
                assertEquals("Passwords / Bank / Work", reopened.entries.single { it.title == "Work entry" }.group)
                assertEquals(1, reopened.group(banking.hexString())!!.entries)
            }
            assertThrows(IllegalArgumentException::class.java) { saver.edit(moved, database.key) { moveGroup(it, banking, work.uuid) } }
            assertThrows(IllegalArgumentException::class.java) { saver.edit(moved, database.key) { moveGroup(it, passwords.uuid, banking) } }
            assertThrows(GroupMissingException::class.java) { saver.edit(moved, database.key) { renameGroup(it, ByteArray(16) { 9 }, "x") } }
            // KeePass's own fields for a new group, and the move noted where Work came from.
            val document = document(moved, database.key)
            val node = groups(document.root).single { it.child("Name")?.text == "Bank" }
            assertEquals("48", node.child("IconID")!!.text)
            val workNode = groups(document.root).single { it.child("Name")?.text == "Work" }
            assertArrayEquals(passwords.uuid, decodeBase64(workNode.child("PreviousParentGroup")!!.text!!))
            document.clear()
        }
    }

    @Test
    fun movesAnExistingEntryToAnotherGroup() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val work = database.groups[1]
            val live = database.entries.single { it.title == "Live entry" }
            val saved = saver.save(original, database.key!!, live.uuid, fields("Live entry", "moved", "pw"), work.uuid)
            saver.open(saved.bytes, database.key).use { reopened ->
                val entry = reopened.entries.single { it.uuid.contentEquals(live.uuid) }
                assertEquals("Passwords / Work", entry.group)
                assertArrayEquals(work.uuid, entry.groupUuid)
                assertEquals("moved", entry.field("UserName").text())
            }
        }
    }

    @Test
    fun deletingAGroupMovesItToTheBinAndRestoringPutsItBack() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val (passwords, work) = database.groups
            val deleted = saver.edit(original, database.key!!) { deleteGroup(it, work.uuid) }
            saver.open(deleted, database.key).use { reopened ->
                assertEquals(listOf("Passwords"), reopened.groups.map { it.path })
                val binned = reopened.binnedGroups.single { it.uuid.contentEquals(work.uuid) }
                assertEquals(1, binned.entries)
                assertEquals("Passwords", binned.restoreTo)
                assertTrue(reopened.binned.any { it.title == "Work entry" })
            }
            val restored = saver.edit(deleted, database.key) { restoreGroup(it, work.uuid) }
            saver.open(restored, database.key).use { reopened ->
                assertEquals(listOf("Passwords", "Passwords / Work"), reopened.groups.map { it.path })
                assertEquals("Passwords / Work", reopened.entries.single { it.title == "Work entry" }.group)
                assertTrue(reopened.binnedGroups.none { it.uuid.contentEquals(work.uuid) })
            }
            assertThrows(IllegalArgumentException::class.java) { saver.edit(original, database.key) { deleteGroup(it, passwords.uuid) } }
        }
    }

    @Test
    fun refusesToDeleteAGroupThatHoldsTheRecycleBin() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val key = database.key!!
            val work = database.groups.single { it.path == "Passwords / Work" }
            // In Work itself or a group inside it, and with the bin turned on or off.
            for ((deeper, off) in listOf(false to false, true to false, false to true)) {
                val nested = withBinInWork(original, key, deeper, off)
                assertThrows(GroupHoldsBinException::class.java) { saver.edit(nested, key) { deleteGroup(it, work.uuid) } }
            }
            // A group beside the bin is deleted into it as ever, and the group holding both stays.
            val nested = withBinInWork(original, key, deeper = false, off = false)
            val spare = reader.open(nested.inputStream(), password()).use { opened -> opened.groups.single { it.name == "Spare" } }
            saver.open(saver.edit(nested, key) { deleteGroup(it, spare.uuid) }, key).use { reopened ->
                assertTrue(reopened.binnedGroups.any { it.uuid.contentEquals(spare.uuid) })
                assertEquals(listOf("Passwords", "Passwords / Work"), reopened.groups.map { it.path })
                assertEquals("Passwords / Work", reopened.entries.single { it.title == "Work entry" }.group)
                assertEquals(database.binned.map { it.title }.sorted(), reopened.binned.map { it.title }.sorted())
            }
        }
    }

    @Test
    fun marksTheGroupsThatHoldTheRecycleBin() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            // The bin is in the root group, as KeePass creates it.
            assertEquals(listOf(true, false), database.groups.map { it.holdsRecycleBin })
            for (deeper in listOf(false, true)) {
                reader.open(withBinInWork(original, database.key!!, deeper, off = false).inputStream(), password()).use { nested ->
                    val holding = nested.groups.filter { it.holdsRecycleBin }.map { it.path }
                    val expected = listOf("Passwords", "Passwords / Work") + if (deeper) listOf("Passwords / Work / Inner") else emptyList()
                    assertEquals(expected, holding)
                    assertFalse(nested.groups.single { it.name == "Spare" }.holdsRecycleBin)
                }
            }
        }
    }

    @Test
    fun deletingAGroupInTheBinDeletesItAndItsEntriesForGood() {
        val original = bytes("recycle-bin.kdbx")
        open("recycle-bin.kdbx").use { database ->
            val work = database.groups[1]
            val entry = database.entries.single { it.title == "Work entry" }
            val binned = saver.edit(original, database.key!!) { deleteGroup(it, work.uuid) }
            val gone = saver.edit(binned, database.key) { deleteGroup(it, work.uuid) }
            saver.open(gone, database.key).use { reopened ->
                assertTrue(reopened.binnedGroups.none { it.uuid.contentEquals(work.uuid) })
                assertTrue(reopened.binned.none { it.uuid.contentEquals(entry.uuid) })
            }
            val document = document(gone, database.key)
            val records = document.root.child("Root")!!.child("DeletedObjects")!!.childrenNamed("DeletedObject")
                .map { decodeBase64(it.child("UUID")!!.text!!) }
            assertTrue(records.any { it.contentEquals(work.uuid) } && records.any { it.contentEquals(entry.uuid) })
            document.clear()
        }
    }

    private fun saltRange(parameters: ByteArray): IntRange {
        val marker = byteArrayOf(0x42, 1, 0, 0, 0, 'S'.code.toByte())
        val start = (0..parameters.size - marker.size).single { at ->
            marker.indices.all { parameters[at + it] == marker[it] }
        } + marker.size
        val length = java.nio.ByteBuffer.wrap(parameters, start, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        return start + 4 until start + 4 + length
    }

    private fun withSubgroup(original: ByteArray, file: String = "modern-argon2id.kdbx"): ByteArray = open(file).use { database ->
        rewrite(original, database.key!!) { document ->
            val top = document.root.child("Root")!!.child("Group")!!
            top.add("Group").apply {
                add("UUID", Base64.getEncoder().encodeToString(ByteArray(16) { 3 }))
                add("Name", "Banking")
            }
        }
    }

    /**
     * recycle-bin.kdbx with its recycle bin moved into the group Work, as KeePass apps let it be, or
     * [deeper] into a group Inner inside Work, and turned [off] if asked. Work also gets an empty
     * group Spare beside it.
     */
    private fun withBinInWork(original: ByteArray, key: KdbxKey, deeper: Boolean, off: Boolean): ByteArray = rewrite(original, key) { document ->
        val all = groups(document.root)
        val bin = all.single { it.child("Name")?.text == "Recycle Bin" }
        val work = all.single { it.child("Name")?.text == "Work" }
        all.single { group -> group.children.any { it === bin } }.children.remove(bin)
        val target = if (!deeper) work else work.add("Group").apply {
            add("UUID", Base64.getEncoder().encodeToString(ByteArray(16) { 5 }))
            add("Name", "Inner")
        }
        target.children.add(bin)
        work.add("Group").apply {
            add("UUID", Base64.getEncoder().encodeToString(ByteArray(16) { 6 }))
            add("Name", "Spare")
        }
        if (off) {
            val meta = document.root.child("Meta")!!
            (meta.child("RecycleBinEnabled") ?: meta.add("RecycleBinEnabled")).text = "False"
        }
    }

    private fun rewrite(bytes: ByteArray, key: KdbxKey, edit: (KdbxDocument) -> Unit): ByteArray {
        val document = document(bytes, key)
        edit(document)
        val output = ByteArrayOutputStream()
        val transformed = key.transformed()
        KdbxWriter(chaCha20 = jvmChaCha).save(output, document.header, transformed, document.binaries, document::write)
        document.clear()
        return output.toByteArray()
    }

    private fun groups(node: XmlNode): List<XmlNode> = node.children.flatMap { child ->
        when (child.name) {
            "Group" -> listOf(child) + groups(child)
            "Root" -> groups(child)
            else -> emptyList()
        }
    }

    private fun fields(title: String, user: String, password: String) = listOf(
        EntryField("Title", title.toByteArray(), false),
        EntryField("UserName", user.toByteArray(), false),
        EntryField("Password", password.toByteArray(), true),
        EntryField("URL", ByteArray(0), false),
        EntryField("Notes", ByteArray(0), false),
    )

    private fun document(bytes: ByteArray, key: KdbxKey): KdbxDocument =
        reader.decryptWithKey(ByteArrayInputStream(bytes), key) { header, payload ->
            KdbxDocument.read(header, payload, jvmChaCha) {}
        }

    private fun entries(node: XmlNode): List<XmlNode> = node.children.flatMap { child ->
        when (child.name) {
            "Entry" -> listOf(child)
            "Group", "Root" -> entries(child)
            else -> emptyList()
        }
    }

    private fun same(a: XmlNode, b: XmlNode): Boolean =
        a.name == b.name && a.attributes == b.attributes && a.text == b.text &&
            (a.secret?.contentEquals(b.secret) ?: (b.secret == null)) &&
            a.children.size == b.children.size && a.children.indices.all { same(a.children[it], b.children[it]) }

    private fun header(bytes: ByteArray): KdbxHeader = KdbxHeader.read(DataInputStream(bytes.inputStream()))

    private fun open(file: String): Database = reader.open(bytes(file).inputStream(), password())

    private fun bytes(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/kdbx/$name")).use { it.readBytes() }

    private fun password(): CharArray = "fixture-only".toCharArray()

    private fun modernKeyFile() = ByteArray(32) { (it + 0x60).toByte() }.inputStream()

    private fun assertSampleTitle(database: Database) = assertEquals(listOf("Sample entry"), database.entries.map { it.title })

    private fun keyFile() = bytes("fixture.keyx").inputStream()

    /** A fixed-length slot, as the KDBX 3 fixture was made with: the HMAC covers the whole padded challenge. */
    private fun legacyYubiKey(challenge: ByteArray): ByteArray = javax.crypto.Mac.getInstance("HmacSHA1").run {
        init(SecretKeySpec(ByteArray(20) { (it + 1).toByte() }, "HmacSHA1"))
        doFinal(challenge)
    }

    private fun modernYubiKey(challenge: ByteArray): ByteArray = javax.crypto.Mac.getInstance("HmacSHA1").run {
        init(SecretKeySpec(ByteArray(20) { (it + 1).toByte() }, "HmacSHA1"))
        // A variable-length slot calculates HMAC over the original KDF seed.
        doFinal(challenge.copyOf(32))
    }

    private fun DatabaseEntry.field(name: String): DatabaseField = fields.single { it.name == name }

    private fun DatabaseEntry.entryFields(): List<EntryField> = fields.map { EntryField(it.name, it.text().toByteArray(), it.protected) }

    /** These fields with [name] set to [value], keeping its protection, or added unprotected if they have none. */
    private fun List<EntryField>.setting(name: String, value: String): List<EntryField> =
        if (any { it.name == name }) map { if (it.name == name) EntryField(name, value.toByteArray(), it.protected) else it }
        else this + EntryField(name, value.toByteArray(), false)
}
