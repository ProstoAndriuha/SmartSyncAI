package smartsync

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

internal fun teamSmoke() {
    val id = UUID.randomUUID().toString().take(8)
    val endpoint = System.getenv("SMARTSYNC_ENDPOINT") ?: DEFAULT_ENDPOINT
    val password = UUID.randomUUID().toString()
    val a = TeamServer.authenticate(endpoint, "qa-a-$id", password, register = true)
    val b = TeamServer.authenticate(endpoint, "qa-b-$id", password, register = true)
    val projectId = a.createProject("Verificare automată $id")
    val projectA = a.projects().single { it.id == projectId && it.owner }
    check(b.projects().isEmpty())
    check((runCatching { b.manifest(projectA) }.exceptionOrNull() as? TeamRequestException)?.status == 404)
    val invitation = a.invite(projectA)
    check(b.joinProject(invitation) == projectId)
    check(runCatching { b.joinProject(invitation) }.isFailure)
    val projectB = b.projects().single { it.id == projectId && !it.owner && it.editable }
    val signedIn = TeamServer.authenticate(endpoint, b.member, password, register = false)
    check(signedIn.projects() == b.projects())
    signedIn.logout()
    check((runCatching { signedIn.projects() }.exceptionOrNull() as? TeamRequestException)?.status == 401)

    val temp = Files.createTempDirectory("smartsync-integration-").toFile()
    try {
        val rootA = Files.createDirectory(temp.toPath().resolve("andrei"))
        val rootB = Files.createDirectory(temp.toPath().resolve("colleague"))
        val databaseA = temp.toPath().resolve("a.sqlite")
        val workspaceA = Workspace(databaseA)
        val workspaceB = Workspace(temp.toPath().resolve("b.sqlite"))
        workspaceA.linkProject(rootA, a.accountIdentity, projectA)
        check(Workspace(databaseA).linkedProject(rootA, a.accountIdentity) == projectA)
        check(Workspace(databaseA).linkedProject(rootA, b.accountIdentity) == null)
        val sessionFile = temp.toPath().resolve("session")
        a.saveSession(sessionFile)
        val session = Files.readAllLines(sessionFile)
        check(TeamServer(session[0], session[1]).projects() == a.projects())
        val syncA = TeamSync(workspaceA, a, projectA)
        val syncB = TeamSync(workspaceB, b, projectB)
        val file = "config.json"
        val fileA = rootA.resolve(file)
        val fileB = rootB.resolve(file)
        fun refresh(workspace: Workspace, root: Path) = workspace.inspect(root, mode = true)
        fun finishSaving(server: TeamServer, project: TeamProject, view: SyncView): SyncView {
            view.locks.filter { it.owner == server.member && it.kind == "autosave" }.forEach {
                server.setLock(project, it.path, release = true)
            }
            return view
        }
        fun autoA() = finishSaving(a, projectA, syncA.synchronize(refresh(workspaceA, rootA)).second)
        fun autoB() = finishSaving(b, projectB, syncB.synchronize(refresh(workspaceB, rootB)).second)

        Files.writeString(fileA, """{"retries":2,"timeout":3}""")
        val first = autoA().manifest.revision
        autoB()
        check(Files.readString(fileB) == Files.readString(fileA))

        runBlocking {
            coroutineScope {
                val worker = launch {
                    monitorProject(temp.toPath().resolve("b.sqlite"), ProjectMount(rootB, projectB), b,
                        { false }, { 0 }, { _, _ -> }, {}, { false })
                }
                try {
                    delay(750)
                    Files.writeString(rootA.resolve("fast-sync.txt"), "Automatic transfer")
                    autoA()
                    val started = System.nanoTime()
                    withTimeout(8000) {
                        while (!Files.isRegularFile(rootB.resolve("fast-sync.txt"))) delay(100)
                    }
                    check(Files.readString(rootB.resolve("fast-sync.txt")) == "Automatic transfer")
                    println("PASS automatic remote delivery in " + (System.nanoTime() - started) / 1_000_000 + " ms")
                } finally { worker.cancelAndJoin() }
            }
        }

        val stalePath = "stale-editor.txt"
        val staleA = rootA.resolve(stalePath)
        val staleB = rootB.resolve(stalePath)
        Files.writeString(staleA, "choice=original\n")
        autoA()
        autoB()
        Files.writeString(staleA, "choice=owner\n")
        autoA()
        autoB()
        check(Files.readString(staleB) == "choice=owner\n")
        // The second editor saves an old buffer after receiving the first editor's version.
        Files.writeString(staleB, "choice=friend\n")
        val stale = autoB().conflicts.single { it.path == stalePath }
        check(Files.readString(staleB) == "choice=friend\n")
        check(a.download(projectA, a.manifest(projectA).files.getValue(stalePath)).decodeToString() == "choice=owner\n")
        check(TeamSync(Workspace(temp.toPath().resolve("b.sqlite")), b, projectB)
            .view(refresh(workspaceB, rootB)).conflicts.single { it.path == stalePath } == stale)
        val previewRevision = a.manifest(projectA).revision
        val proposal = syncB.conflictText(refresh(workspaceB, rootB), stale, suggest = true)
        check(proposal.base == "choice=original\n" && proposal.local == "choice=friend\n" && proposal.remote == "choice=owner\n")
        check(a.manifest(projectA).revision == previewRevision)
        check(Files.readString(staleB) == "choice=friend\n")
        syncB.resolve(refresh(workspaceB, rootB), stale, ConflictChoice.LOCAL)
        autoA()
        check(Files.readString(staleA) == "choice=friend\n")
        check(autoB().conflicts.none { it.path == stalePath })
        println("PASS stale editor buffer, persistent conflict, both versions, AI preview without publish and explicit choice")

        val entry = refresh(workspaceA, rootA).files.single { it.path == file }
        val editing = syncA.openForEdit(rootA, entry)
        check(editing?.kind == "edit" && editing.owner == a.member)
        val locked = runCatching { syncB.openForEdit(rootB, entry) }.exceptionOrNull()
        check(locked is TeamRequestException && locked.status == 423)
        val teamProtection = LocalEditProtection(workspaceB, rootB)
        try {
            check(teamProtection.reconcile(b.locks(projectB), b.member).isEmpty())
            check(runCatching { Files.writeString(fileB, "Cannot write from a second editor.") }.isFailure)
            check(Files.readString(fileB) == Files.readString(fileA))
            Files.writeString(fileA, Files.readString(fileA))
        } finally {
            a.setLock(projectA, file, release = true)
            check(teamProtection.reconcile(b.locks(projectB), b.member).isEmpty())
        }
        Files.writeString(fileB, Files.readString(fileA))

        val editorTrial = Files.writeString(rootA.resolve("editor-trial.txt"), "Before editing.")
        autoA()
        autoB()
        val editable = refresh(workspaceA, rootA).files.single { it.path == "editor-trial.txt" }
        check(syncA.openForEdit(rootA, editable)?.kind == "edit")
        Files.writeString(editorTrial, "Final save before release.")
        syncA.finishFileEdit(rootA, editable.path)
        check(a.locks(projectA).none { it.path == editable.path })
        autoB()
        check(Files.readString(rootB.resolve(editable.path)) == Files.readString(editorTrial))

        // Both editors change the same saved line from the same common base while disconnected.
        Files.writeString(fileA, """{"retries":2,"timeout":8}""")
        Files.writeString(fileB, """{"retries":4,"timeout":3}""")
        val brieflyHeld = autoA().locks.single { it.path == file }
        check(brieflyHeld.kind == "autosave" && brieflyHeld.owner == a.member)
        check((runCatching { a.publish(projectA, first, emptyMap()) }.exceptionOrNull() as? TeamRequestException)?.status == 409)
        check(autoB().conflicts.isEmpty()) { "The compatible same-line edit was not merged." }
        autoA()
        val merged = Files.readString(fileA).replace(Regex("\\s+"), "")
        check("\"retries\":4" in merged && "\"timeout\":8" in merged)
        check(Files.readString(fileA) == Files.readString(fileB))

        val keys = "keys-renamed.json"
        val keysA = rootA.resolve(keys)
        val keysB = rootB.resolve(keys)
        Files.writeString(keysA, "{\n  \"oldA\": 1,\n  \"oldB\": 2\n}\n")
        autoA()
        autoB()
        val renamedA = "{\n  \"new\": 1,\n  \"oldB\": 2\n}\n"
        val renamedB = "{\n  \"oldA\": 1,\n  \"new\": 2\n}\n"
        Files.writeString(keysA, renamedA)
        Files.writeString(keysB, renamedB)
        autoA()
        val incompatibleKeys = autoB().conflicts.single { it.path == keys }
        check(Files.readString(keysB) == renamedB)
        check(syncB.conflictText(refresh(workspaceB, rootB), incompatibleKeys).draft == null)
        check(a.download(projectA, a.manifest(projectA).files.getValue(keys)).decodeToString() == renamedA)
        syncB.resolve(refresh(workspaceB, rootB), incompatibleKeys, ConflictChoice.SERVER)

        val reviewFile = "mode.txt"
        Files.writeString(rootA.resolve(reviewFile), "mode=original\n")
        autoA()
        autoB()
        Files.writeString(rootA.resolve(reviewFile), "mode=production-only\n")
        Files.writeString(rootB.resolve(reviewFile), "mode=development-only\n")
        Files.writeString(rootB.resolve("notes.txt"), "Independent change\n")
        autoA()
        val pending = autoB()
        check(pending.conflicts.single().path == reviewFile)
        check(Files.readString(rootB.resolve(reviewFile)) == "mode=development-only\n")
        check("notes.txt" in pending.manifest.files)
        syncB.resolve(refresh(workspaceB, rootB), pending.conflicts.single(), ConflictChoice.SERVER)
        check(Files.readString(rootB.resolve(reviewFile)) == "mode=production-only\n")

        val last = workspaceA.history(rootA).first { entry -> entry.files.any { it.path == file } }
        val change = last.files.single { it.path == file }
        val observed = refresh(workspaceA, rootA).files.first { it.path == file }.sha
        workspaceA.restore(rootA, change, requireNotNull(change.before), observed)
        autoA()
        autoB()
        check(Files.readString(fileA) == Files.readString(fileB))
        Files.delete(fileB)
        val deletion = autoB().conflicts.single { it.path == file }
        syncB.resolve(refresh(workspaceB, rootB), deletion, ConflictChoice.LOCAL)
        autoA()
        check(!Files.exists(fileA))
        check(workspaceA.history(rootA).any { entry -> entry.files.any { it.path == file && it.kind == "Șters" } })

        val folderA = Files.createDirectory(rootA.resolve("folder-to-file"))
        Files.writeString(folderA.resolve("old.txt"), "previously shared")
        autoA()
        autoB()
        Files.delete(folderA.resolve("old.txt"))
        Files.delete(folderA)
        Files.writeString(folderA, "replacement file")
        autoA()
        check(autoB().blockedPaths.isEmpty())
        check(Files.readString(rootB.resolve("folder-to-file")) == "replacement file")

        val occupiedA = Files.createDirectory(rootA.resolve("occupied"))
        Files.writeString(occupiedA.resolve("old.txt"), "previously shared")
        autoA()
        autoB()
        val occupiedB = rootB.resolve("occupied")
        val ignored = Files.createDirectory(occupiedB.resolve("build")).resolve("private.txt")
        Files.writeString(ignored, "keep ignored file")
        val unsynced = Files.writeString(occupiedB.resolve("local-only.txt"), "keep new local file")
        Files.delete(occupiedA.resolve("old.txt"))
        Files.delete(occupiedA)
        Files.writeString(occupiedA, "new file on server")
        Files.writeString(rootA.resolve("independent-download.txt"), "B can still download")
        Files.writeString(rootB.resolve("independent-upload.txt"), "B can still publish")
        autoA()
        val blocked = autoB()
        check("occupied" in blocked.blockedPaths && "occupied/local-only.txt" in blocked.blockedPaths)
        check(Files.readString(ignored) == "keep ignored file" && Files.readString(unsynced) == "keep new local file")
        check(Files.readString(rootB.resolve("independent-download.txt")) == "B can still download")
        check("independent-upload.txt" in blocked.manifest.files && "occupied/local-only.txt" !in blocked.manifest.files)
        Files.move(occupiedB.resolve("build"), rootB.resolve("build"))
        Files.move(unsynced, rootB.resolve("moved-local.txt"))
        check(autoB().blockedPaths.isEmpty())
        check(Files.readString(occupiedB) == "new file on server")
        autoA()

        val draft = rootA.resolve("manual.txt")
        Files.writeString(draft, "Trebuie aprobat înainte de publicare.\n")
        val review = workspaceA.inspect(rootA, mode = false)
        check(review.pending.single().path == "manual.txt")
        check("manual.txt" !in syncA.synchronize(review).second.manifest.files)
        val approved = workspaceA.inspect(rootA, approve = review)
        check(approved.pending.isEmpty() && !approved.automatic)
        check("manual.txt" in syncA.synchronize(approved).second.manifest.files)
        autoB()
        check(Files.readString(rootB.resolve("manual.txt")) == Files.readString(draft))
        check(inviteCode("smartsync://invite/" + "a".repeat(32)) == "a".repeat(32))
        check(inviteCode("https://untrusted.test/smartsync/invite/" + "a".repeat(32)) == null)
        val secondId = a.createProject("Al doilea director $id")
        val second = a.projects().single { it.id == secondId }
        val secondRoot = Files.createDirectory(temp.toPath().resolve("andrei-two"))
        workspaceA.inspect(secondRoot, mode = true)
        workspaceA.linkProject(secondRoot, a.accountIdentity, second)
        check(runCatching { workspaceA.linkProject(rootA, a.accountIdentity, second) }.isFailure)
        val nested = Files.createDirectory(rootA.resolve("nested"))
        check(runCatching { workspaceA.linkProject(nested, a.accountIdentity, second) }.isFailure)
        val stored = Workspace(databaseA).linkedProjects(a.accountIdentity).associateBy { it.project.id }
        check(stored.getValue(projectA.id).root == rootA.toRealPath())
        check(stored.getValue(second.id).root == secondRoot.toRealPath())

        Files.writeString(rootA.resolve("background-first.txt"), "A")
        Files.writeString(secondRoot.resolve("background-second.txt"), "B")
        // Commit the first workspace's local changes because it is in review mode.
        workspaceA.inspect(rootA, approve = workspaceA.inspect(rootA))
        runBlocking {
            coroutineScope {
                val workers = stored.values.map { bind ->
                    launch { monitorProject(databaseA, bind, a, { false }, { 0 }, { _, _ -> }, {}, { false }) }
                }
                try {
                    withTimeout(20_000) {
                        while (true) {
                            val firstFiles = a.manifest(projectA).files
                            val secondFiles = a.manifest(second).files
                            if ("background-first.txt" in firstFiles && "background-second.txt" in secondFiles) {
                                check("background-first.txt" !in secondFiles && "background-second.txt" !in firstFiles)
                                break
                            }
                            delay(300)
                        }
                    }
                } finally {
                    workers.forEach { it.cancelAndJoin() }
                }
            }
        }
        val standalone = Files.writeString(temp.toPath().resolve("share-test.txt"), "Partajare prin clientul SmartSync.")
        val receipt = a.deliver(standalone, pdf = false)
        try {
            check(receipt.name == standalone.fileName.toString() && receipt.bytes == Files.size(standalone))
            val request = java.net.http.HttpRequest.newBuilder(java.net.URI(receipt.link + "/download")).build()
            val downloaded = java.net.http.HttpClient.newHttpClient().send(request,
                java.net.http.HttpResponse.BodyHandlers.ofByteArray())
            check(downloaded.statusCode() == 200 && downloaded.body().contentEquals(Files.readAllBytes(standalone)))
            check((runCatching { b.revokeDelivery(receipt.code) }.exceptionOrNull() as? TeamRequestException)?.status == 404)
        } finally {
            a.revokeDelivery(receipt.code)
        }
        verifyLiveMembership(a, b, temp.toPath(), id)
        val automaticFolder = invitationFolder(projectB, b.member, temp.toPath())
        check(automaticFolder.startsWith(temp.toPath().resolve("SmartSync")))
        check(automaticFolder == invitationFolder(projectB, b.member, temp.toPath()))
        check(automaticFolder != invitationFolder(second, b.member, temp.toPath()))
        Files.createDirectories(automaticFolder)
        val automaticStore = Workspace(temp.toPath().resolve("automatic.sqlite"))
        automaticStore.linkProject(automaticFolder, b.accountIdentity, projectB)
        val automaticSync = TeamSync(automaticStore, b, projectB)
        automaticSync.synchronize(automaticStore.inspect(automaticFolder, mode = true))
        check(Files.exists(automaticFolder.resolve("manual.txt")))
        val beforeLeave = Files.readString(automaticFolder.resolve("manual.txt"))
        b.reportStatus(projectB, "ready")
        val clients = a.clients(projectA)
        val reported = clients.single { it.user == b.member }
        check(reported.version == APP_VERSION && reported.state == "ready" && reported.seen > 0)
        check((runCatching { b.clients(projectB) }.exceptionOrNull() as? TeamRequestException)?.status == 403)
        check((runCatching { b.reportStatus(projectB, "invalid") }.exceptionOrNull() as? TeamRequestException)?.status == 400)
        check(a.audit(projectA).any { it.action == "client_status" && it.user == b.member })
        b.setLock(projectB, "manual.txt", release = false)
        b.leaveProject(projectB)
        automaticStore.unlinkProject(b.accountIdentity, projectB)
        check(b.projects().none { it.id == projectB.id })
        check(automaticStore.linkedProjects(b.accountIdentity).isEmpty())
        check(Files.readString(automaticFolder.resolve("manual.txt")) == beforeLeave)
        check(a.locks(projectA).none { it.owner == b.member })
        check(a.clients(projectA).none { it.user == b.member })
        check((runCatching { b.manifest(projectB) }.exceptionOrNull() as? TeamRequestException)?.status == 404)
        check(b.joinProject(a.invite(projectA)) == projectId)
        check((runCatching { b.deleteProject(projectB) }.exceptionOrNull() as? TeamRequestException)?.status == 403)
        val revokedInvitation = a.invite(projectA)
        a.deleteProject(projectA)
        check(a.projects().none { it.id == projectId })
        check(b.projects().none { it.id == projectId })
        check((runCatching { b.joinProject(revokedInvitation) }.exceptionOrNull() as? TeamRequestException)?.status == 404)
        check((runCatching { b.manifest(projectB) }.exceptionOrNull() as? TeamRequestException)?.status == 404)
        check(Files.readString(automaticFolder.resolve("manual.txt")) == beforeLeave)
        println("PASS owner delete, member denied, all membership removed, invitation revoked, local files preserved")
        println("PASS owner diagnostic status, version, audit, member access denied and cleanup on leave")
        println("PASS automatic invitation folder, download, leave, local files retained, access revoked, rejoin")
        println("PASS: conturi, permisiuni, invitație, reluare, reconectare la două directoare, sincronizare simultană, rezervare și eliberare, combinare structurală, conflict, restaurare și ștergere.")
    } finally {
        temp.deleteRecursively()
    }
}


private fun verifyLiveMembership(owner: TeamServer, member: TeamServer, sandbox: Path, suffix: String) = runBlocking {
    val projectId = owner.createProject("Permisiuni în timp real $suffix")
    val owned = owner.projects().single { it.id == projectId }
    check(member.joinProject(owner.invite(owned)) == projectId)
    val initial = member.projects().single { it.id == projectId }
    check(initial.editable && !initial.manages)

    val ownerRoot = Files.createDirectory(sandbox.resolve("access-owner")).toRealPath()
    val memberRoot = Files.createDirectory(sandbox.resolve("access-member")).toRealPath()
    val ownerWorkspace = Workspace(sandbox.resolve("access-owner.sqlite"))
    val memberDb = sandbox.resolve("access-member.sqlite")
    val memberWorkspace = Workspace(memberDb)
    memberWorkspace.linkProject(memberRoot, member.accountIdentity, initial)
    memberWorkspace.inspect(memberRoot, mode = true)
    var currentRole = initial.roleName
    var paused = false
    var synchronized = false
    var revoked = false

    suspend fun await(check: () -> Boolean) = withTimeout(15_000) {
        while (!check()) delay(100)
    }

    val worker = launch {
        monitorProject(memberDb, ProjectMount(memberRoot, initial), member,
            isPaused = { paused },
            refreshRequest = { 0 },
            onStatus = { status, _ -> synchronized = synchronized || status.lastSuccess != null },
            onLocks = {},
            onExpired = { false },
            onUnavailable = { revoked = true },
            onMembership = { currentRole = it.roleName })
    }
    try {
        await { synchronized }
        paused = true
        owner.changeMember(owned, member.member, "reader")
        await { currentRole == "reader" }
        check(Workspace(memberDb).linkedProject(memberRoot, member.accountIdentity)?.roleName == "reader")
        val draft = Files.writeString(memberRoot.resolve("local-draft.txt"), "Local draft retained on downgrade")
        Files.writeString(ownerRoot.resolve("incoming.txt"), "Reader still receives changes")
        val ownerSync = TeamSync(ownerWorkspace, owner, owned)
        ownerSync.synchronize(ownerWorkspace.inspect(ownerRoot, mode = true)).second.locks
            .filter { it.owner == owner.member && it.kind == "autosave" }
            .forEach { owner.setLock(owned, it.path, release = true) }
        val incoming = memberRoot.resolve("incoming.txt")
        paused = false
        await { Files.isRegularFile(incoming) }
        check(Files.readString(incoming) == "Reader still receives changes")
        check(Files.readString(draft) == "Local draft retained on downgrade")
        check("local-draft.txt" !in owner.manifest(owned).files)

        owner.changeMember(owned, member.member, "admin")
        await { currentRole == "admin" }
        check(Workspace(memberDb).linkedProject(memberRoot, member.accountIdentity)?.manages == true)
        await { "local-draft.txt" in owner.manifest(owned).files }

        paused = true
        owner.changeMember(owned, member.member, "remove")
        await { revoked }
        check(Workspace(memberDb).linkedProjects(member.accountIdentity).isEmpty())
        check(Files.readString(draft) == "Local draft retained on downgrade")
        check((runCatching { member.manifest(initial) }.exceptionOrNull() as? TeamRequestException)?.status == 404)
        println("PASS open monitor tracks editor → reader → admin → removed, read-only download and local data retention")
    } finally {
        worker.cancelAndJoin()
        owner.deleteProject(owned)
    }
}
