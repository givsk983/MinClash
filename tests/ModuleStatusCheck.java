package io.minclash.app;

import java.io.IOException;

public final class ModuleStatusCheck {
    public static void main(String[] args) throws Exception {
        require(Module.commandFailure(Module.Command.START, "Enable the MinClash module in Magisk first.")
            .getMessage().contains("Root 管理器"), "manager-neutral error for published runtimes");
        require(Module.commandFailure(Module.Command.START,
                "MinClash: Update lock unavailable. Wait for the current operation and retry.\nMINCLASH_BUSY\n")
            .getMessage().contains("稍后重试"), "busy start asks for a retry (M17)");
        Module.Status active = Module.parseStatus("version=0.0.1\nstate=running\nprofile=1\nboot=1\nenabled=1\ncontrol=1\n");
        require(active.installed() && active.state.equals("running") && active.profile && active.boot
            && active.enabled && active.control && active.version.equals("0.0.1"), "active module");
        String split = "layout=split-v1\nbootstrapApi=1\nrevision=45\n";
        Module.Status broken = Module.parseStatus(split + "state=stopped\n");
        require(broken.installed() && broken.split.repair() && broken.functionalRevision() == 0
            && !broken.updateAvailable(46), "missing runtime never suggests reflashing bootstrap");
        require(!broken.supportsBypass() && !broken.hotspotSummary().contains("重启"),
            "missing runtime cannot imply Go support or a reboot");
        String prepared = "state=stopped\nupdate_phase=prepared\ncandidate_revision=44\ntransaction_id="
            + "a".repeat(64) + "\n";
        Module.Status initial = Module.parseStatus(split + prepared);
        require(initial.split.firstUse() && !initial.split.repair() && !initial.split.writable()
            && initial.functionalRevision() == 0 && initial.split.summary().contains("首次启动"),
            "first install without a confirmed runtime");
        String live = split + "state=running\nenabled=1\nsplit_live=1\n";
        Module.Status oldBoot = Module.parseStatus(live + "pending=1.3.10\n");
        require(oldBoot.restartBlockedUntilReboot() && oldBoot.restartBlockedMessage().contains("1.3.10"),
            "staged package blocks restart on bootstraps without staged_start");
        try { oldBoot.requireRestartable(); throw new AssertionError("restart allowed"); }
        catch (IOException expected) { require(expected.getMessage().contains("重启手机"), "restart refusal wording"); }
        require(!Module.parseStatus(live + "pending=1.3.11\nstaged_start=1\n").restartBlockedUntilReboot(),
            "fixed bootstrap restarts with a staged package");
        require(!Module.parseStatus(live).restartBlockedUntilReboot(), "nothing staged");
        require(!Module.parseStatus("version=0.0.1\nstate=running\nenabled=1\npending=0.0.2\n").restartBlockedUntilReboot(),
            "legacy layout is not affected by M16");
        Module.parseStatus(live + "staged_start=1\n").requireRestartable();
        require(Module.parseStatus(live + "pending=1.3.13\npending_image=1\nstaged_start=1\n").restartBlockedUntilReboot(),
            "image staging blocks restart on bootstraps without staged_image_start (M20)");
        require(!Module.parseStatus(live + "pending=1.3.13\npending_image=1\nstaged_start=1\nstaged_image_start=1\n")
            .restartBlockedUntilReboot(), "fixed bootstrap restarts during image staging");
        require(!Module.parseStatus(live + "pending=1.3.13\nstaged_start=1\nstaged_image_start=1\n").restartBlockedUntilReboot(),
            "directory staging still relies on staged_start");
        Module.Status legacyImage = Module.parseStatus("version=1.2.9\nrevision=40\nstate=running\nenabled=1\npending=1.3.13\npending_image=1\n");
        require(legacyImage.split == null && legacyImage.hasPendingModule() && !legacyImage.restartBlockedUntilReboot(),
            "image staging marker never turns a legacy install into a split one");
        Module.Status missingHelper = Module.parseStatus(split + prepared + "split_live=1\n");
        require(missingHelper.requiresProtectionCheck(), "missing first-use helper cannot disable checks");
        try { Module.firstPolicyScript(missingHelper.split); throw new AssertionError("missing identities"); }
        catch (IOException expected) { }
        byte[] bannerOnly = "banner\nMINCLASH_ROOT_OK\n".getBytes();
        require(Module.rootPayloadOffset(bannerOnly) == bannerOnly.length, "banner is not a reply");
        byte[] marker = "MINCLASH_ROOT_OK\n".getBytes();
        for (var command : new Module.Command[]{Module.Command.PROTECTION_POLICY, Module.Command.PROTECTION_GET}) {
            try { Module.rootResult(command, marker, 1); throw new AssertionError(); }
            catch (IOException error) { require(error.getMessage().contains("防泄漏"), "authenticated empty failure"); }
            try { Module.rootResult(command, new byte[0], 1); throw new AssertionError(); }
            catch (IOException error) { require(error.getMessage().contains("su"), "silent su denial"); }
        }
        require(new String(Module.rootResult(Module.Command.API, "banner\nMINCLASH_ROOT_OK\n  raw\n".getBytes(), 0))
            .equals("  raw\n"), "root protocol preserves response bytes");
        String sameRevision = split + prepared + "runtime_revision=44\nselected_id=" + "b".repeat(64)
            + "\ncandidate_id=" + "c".repeat(64) + "\n";
        Module.Status stagedRuntime = Module.parseStatus(sameRevision);
        String details = stagedRuntime.split.details("1.3.3-test");
        require(stagedRuntime.split.writable() && !stagedRuntime.updateAvailable(45)
            && details.contains("b".repeat(12)) && details.contains("c".repeat(12))
            && !details.contains("c".repeat(13)), "same revision uses separate short identities");
        require(Module.parseStatus(sameRevision.replace("c".repeat(64), "b".repeat(64))).split.repair()
            && Module.parseStatus(sameRevision + "failed_id=../unknown\n").split.repair(),
            "conflicting or malformed identities need repair");
        require(Module.parseStatus(prepared).split.repair()
            && Module.parseStatus(split + prepared + "transaction_id=bad\n").split.repair(),
            "incomplete metadata and duplicate fields fail closed");
        Module.Status restoring = Module.parseStatus(split + "state=stopped\nruntime_revision=44\n"
            + "update_phase=verifying\nlast_error=invalid\n");
        require(!restoring.split.writable() && restoring.split.summary().contains("恢复"),
            "rollback in progress prevents profile writes");
        Module.Status recovered = Module.parseStatus(split + "state=stopped\nruntime_revision=44\n"
            + "update_phase=rollback\nlast_error=interrupted\n");
        require(recovered.split.writable() && recovered.split.details("1.3.3-test").contains("切换中断"),
            "rollback diagnostics survive reopening");
        var lab = new BundledModule.Info("1.3.3-test", 55, 45, true, true, "1.3.2", 44, "c".repeat(64));
        String labReady = split + "split_lab=1\nenabled=1\nstate=stopped\nupdate_phase=confirmed\nruntime_revision=44\n"
            + "transaction_id=" + "d".repeat(64) + "\nselected_id=" + "b".repeat(64) + "\n";
        require(SplitActions.options(Module.parseStatus(labReady), lab, false).equals(java.util.List.of(SplitActions.Action.UPDATE)),
            "same revision manual lab update");
        var prod = new BundledModule.Info("1.3.3",55,45,true,true,"1.3.3",45,"c".repeat(64));
        var damagedLab = Module.parseStatus(split + "version=1.3.3-test\nstate=stopped\nupdate_phase=repair\n"
            + "test_bootstrap=1\nobserved_revision=44\n");
        require(SplitActions.needsMigration(damagedLab, prod) && !SplitActions.needsMigration(damagedLab, lab)
            && SplitActions.options(damagedLab, prod, false).isEmpty()
            && damagedLab.functionalRevision() == 0 && damagedLab.split.observedRevision() == 44,
            "test bootstrap offers migration without treating observed running revision as verified");
        require(!SplitActions.needsMigration(broken, prod), "unknown bootstrap uses repair advice");
        var upgrade50 = new BundledModule.Info("1.3.8", 60, 50, true, true, "1.3.8", 50, "f".repeat(64));
        String knownTest = labReady + "version=1.3.3-test\nmigration_lab=1\ntest_bootstrap=1\ntest_upgrade=1\n";
        require(upgrade50.offersUpdate(Module.parseStatus(knownTest))
            && upgrade50.offersUpdate(Module.parseStatus(knownTest.replace("confirmed", "repair")))
            && !upgrade50.canStageSplit(Module.parseStatus(knownTest), true)
            && !prod.offersUpdate(Module.parseStatus(knownTest))
            && !upgrade50.offersUpdate(Module.parseStatus(knownTest + "pending=1.3.8\n"))
            && !upgrade50.offersUpdate(Module.parseStatus(knownTest.replace("test_upgrade=1","")))
            && !upgrade50.offersUpdate(Module.parseStatus(knownTest.replace("migration_lab=1","")))
            && !upgrade50.offersUpdate(Module.parseStatus(knownTest.replace("enabled=1","")))
            && !upgrade50.offersUpdate(damagedLab), "verified predecessor only, no pending or standalone install");
        String ready45 = labReady.replace("split_lab=1","split_live=1\nbootstrap_id="+"e".repeat(64))
            .replace("runtime_revision=44","runtime_revision=45");
        require(!Module.parseStatus(labReady).mixed && SplitActions.options(Module.parseStatus(labReady),prod,false).isEmpty(),
            "test bootstrap cannot satisfy production");
        require(!Module.parseStatus(ready45).mixed && SplitActions.options(Module.parseStatus(ready45),prod,false)
            .contains(SplitActions.Action.UPDATE),"missing capability requires real runtime");
        Module.Status beforeHandoff = Module.parseStatus(ready45+"runtime_capabilities=rust,multi-subscription\n");
        require(beforeHandoff.mixed && SplitActions.options(beforeHandoff,prod,false).contains(SplitActions.Action.UPDATE),
            "missing Wi-Fi handoff is an independent runtime upgrade");
        Module.Status supported = Module.parseStatus(ready45+"runtime_capabilities=rust,multi-subscription,wifi-handoff,private-system-dns\n");
        require(supported.mixed && SplitActions.options(supported,prod,false).isEmpty(),"same revision digest alone is not an upgrade");
        var next = new BundledModule.Info("1.3.4",56,46,true,true,"1.3.4",46,"d".repeat(64));
        require(SplitActions.options(supported,next,false).contains(SplitActions.Action.UPDATE),
            "revision 45 bootstrap accepts runtime 46");
        String ready46 = ready45.replace("runtime_revision=45","runtime_revision=46");
        Module.Status early46 = Module.parseStatus(ready46+"runtime_capabilities=rust,multi-subscription,wifi-handoff\n");
        require(!early46.split.privateDns() && SplitActions.options(early46,next,false).contains(SplitActions.Action.UPDATE),
            "same revision without private DNS needs update");
        var phone = Module.parseStatus(ready46+"runtime_capabilities=rust,multi-subscription,wifi-handoff,private-system-dns\nsystem_dns=ready 1\n");
        require(phone.split.privateDns() && phone.split.resolverState().equals("ready 1"),"system resolver capability and UID count");
        String game = ready46.replace("runtime_revision=46", "runtime_revision=47") + "rust_standalone=1\n";
        require(!Module.parseStatus(game).gameAvailable && !Module.parseStatus(ready46 + "rust_standalone=1\ngame_compat=1\n").gameAvailable,
            "game compatibility needs feature and functional revision");
        var stoppedGame = Module.parseStatus(game + "game_compat=1\ngame_configured=1\ngame_active=1\n");
        require(stoppedGame.gameAvailable && stoppedGame.gameConfigured && !stoppedGame.gameActive, "ignore stale game session");
        var runningGame = Module.parseStatus(game.replace("state=stopped", "state=running") +
            "core_running=1\nrunning_revision=47\ngame_compat=1\ngame_configured=1\ngame_active=1\n");
        require(runningGame.gameActive, "game rules active in selected runtime");
        // The repair dispatcher omits the normal runtime flags and revision.
        String repairBase = split + "split_lab=1\nstate=stopped\nupdate_phase=repair\ntransaction_id="
            + "d".repeat(64) + "\nfailed_id=" + lab.runtimeId() + "\n";
        var firstFailure = Module.parseStatus(repairBase);
        require(firstFailure.split.details(lab.version()).contains("需要修复")
            && firstFailure.split.details(lab.version()).contains("c".repeat(12))
            && SplitActions.options(firstFailure, lab, false).equals(java.util.List.of(SplitActions.Action.RETRY)),
            "a failed first install only retries the matching embedded runtime");
        var repairable = Module.parseStatus(repairBase + "selected_id=" + "b".repeat(64) + "\n");
        require(SplitActions.options(repairable, lab, true).equals(
            java.util.List.of(SplitActions.Action.QUERY, SplitActions.Action.RESTORE)),
            "repair with known selection preserves receipt lookup and requires explicit restore");
        require(SplitActions.options(Module.parseStatus(repairBase.replace(lab.runtimeId(), "e".repeat(64))),
            lab, false).isEmpty(), "do not retry a different failed runtime");
        require(SplitActions.options(Module.parseStatus(repairBase + "pending=next\n"), lab, false).isEmpty(),
            "pending manager installation gates repair too");
        require(SplitActions.options(Module.parseStatus(labReady.replace("split_lab=1", "")), lab, true).isEmpty(),
            "no actions without opt-in");
        require(SplitActions.options(Module.parseStatus(labReady + "pending=next\n"), lab, true)
            .equals(java.util.List.of(SplitActions.Action.QUERY)), "pending install blocks changes");
        require(SplitActions.options(Module.parseStatus(sameRevision + "enabled=1\nsplit_lab=1\n"), lab, false)
            .equals(java.util.List.of(SplitActions.Action.CANCEL)), "stopped TUN cannot be started by apply");
        var settled = SplitActions.controls(supported, prod, true, false, 0);
        require(settled.hasTask() && settled.primary() == null && settled.more().isEmpty(),
            "a healthy current installation has task details but no redundant actions");
        require(SplitActions.controls(supported, next, true, false, 0).primary() == SplitActions.Action.UPDATE,
            "runtime upgrade is directly accessible");
        var checking = SplitActions.controls(supported, next, true, true, 2);
        require(checking.hasTask() && checking.primary() == null && checking.more().isEmpty(),
            "automatic task polling blocks other actions and manual queries");
        var missing = SplitActions.controls(supported, next, true, true, 3);
        require(missing.primary() == SplitActions.Action.QUERY && missing.more().isEmpty(),
            "repeated receipt failures offer query only, never resubmission");
        var fix = SplitActions.controls(repairable, lab, true, false, 3);
        require(fix.primary() == SplitActions.Action.RESTORE && fix.more().equals(java.util.List.of(SplitActions.Action.QUERY))
            && SplitActions.controls(firstFailure, lab, false, false, 0).primary() == SplitActions.Action.RETRY,
            "repair and first-install retry stay reachable with optional task lookup");
        var preparedControls = SplitActions.controls(Module.parseStatus(sameRevision + "enabled=1\nsplit_lab=1\n"), lab, false, false, 0);
        require(preparedControls.primary() == null && preparedControls.more().equals(java.util.List.of(SplitActions.Action.CANCEL)),
            "cancel stays secondary when waiting for TUN start");
        String revisions = "update_phase=verifying\nruntime_revision=44\nrunning_revision=43\n";
        require(Module.parseStatus(split + revisions + "state=running\ncore_running=1\n").functionalRevision() == 43
            && Module.parseStatus(split + revisions + "state=stopped\n").functionalRevision() == 44,
            "capabilities come from the actual session or the stopped selection");
        Module.Status fresh = Module.parseStatus("state=missing\n");
        require(!active.runtime.compactOverview()
            && !Module.parseStatus("state=running\nrevision=38\ncore_running=1\n").runtime.compactOverview()
            && Module.parseStatus("state=running\ncore_running=1\ncompact_overview=1\n").runtime.compactOverview(),
            "only a live core advertising the new endpoint enables compact polling");
        Module.Status standalone = Module.parseStatus("state=stopped\nversion=1.2.5\nrevision=36\napp_managed=1\nboot=1\nenabled=1\n");
        require(standalone.appManaged && standalone.boot && !standalone.protection
            && !standalone.updateAvailable(36) && standalone.updateAvailable(37), "SKRoot standalone capabilities");
        checkStandaloneUpdates();
        checkAutoApply();
        require(!active.appManaged && !fresh.appManaged, "legacy and missing modules stay manager-owned");
        require(!active.protection && Module.parseStatus("state=stopped\nrevision=9\nprotection=1\n").protection,
            "protection requires explicit capability, not app or module version text");
        require(!fresh.installed() && !fresh.enabled && !fresh.control && !fresh.profile, "first installation");
        Module.Status staged = Module.parseStatus("pending=0.0.1\r\nstate=missing\r\n");
        require(!staged.installed() && staged.pendingVersion.equals("0.0.1"), "first install awaiting reboot");
        Module.Status upgrade = Module.parseStatus("version=0.2.0\npending=0.0.1\nstate=running\nenabled=1\n");
        require(upgrade.installed() && upgrade.pendingVersion.equals("0.0.1")
            && upgrade.version.equals("0.2.0"), "upgrade preserves active module");
        String queued = "pending=0.1.6\npending_revision=15\n";
        Module.Status queuedFirst = Module.parseStatus("state=missing\n" + queued);
        require(!queuedFirst.installed() && queuedFirst.hasPendingModule() && queuedFirst.pendingUpdateAvailable(16),
            "first install can replace an older staged revision before reboot");
        Module.Status queuedOverActive = Module.parseStatus("state=running\nversion=0.1.6\nrevision=15\n" + queued);
        require(queuedOverActive.pendingUpdateAvailable(16) && !queuedOverActive.pendingUpdateAvailable(15)
            && !queuedOverActive.pendingUpdateAvailable(14), "only newer bundled revisions replace the staged revision");
        require(!Module.parseStatus("state=running\nrevision=17\n" + queued).pendingUpdateAvailable(16),
            "staged upgrade cannot downgrade a newer active revision");
        require(!Module.parseStatus("state=missing\npending=0.1.6\n").pendingUpdateAvailable(16),
            "unknown pending revision does not permit an unverified upgrade");
        require(!staged.pendingUpdateAvailable(1)
            && Module.parseStatus("state=missing\npending=0.0.2\n").pendingFunctionalRevision() == 1,
            "legacy staged cosmetic versions share functional revision one");
        Module.Status legacy = Module.parseStatus("state=stopped\nprofile=1\nenabled=0\n");
        require(legacy.installed() && legacy.version.isEmpty() && !legacy.enabled, "disabled legacy module");
        Module.Status cosmetic = Module.parseStatus("version=0.0.2\nstate=running\ncontrol=1\n");
        require(active.functionalRevision() == 1 && cosmetic.functionalRevision() == 1
            && !active.updateAvailable(1) && !cosmetic.updateAvailable(1),
            "published cosmetic module version change never requires reinstall");
        require(active.updateAvailable(2) && cosmetic.updateAvailable(2), "real module functionality update is offered");
        Module.Status newer = Module.parseStatus("version=0.0.3\nrevision=3\nstate=running\ncontrol=1\n");
        require(!newer.updateAvailable(1) && !newer.updateAvailable(2), "newer installed module is not downgraded");
        Module.Status previousCore = Module.parseStatus("version=0.0.8\nrevision=7\nstate=running\ncontrol=1\n");
        Module.Status recoveredCore = Module.parseStatus("version=0.0.9\nrevision=8\nstate=running\ncontrol=1\n");
        require(previousCore.updateAvailable(8) && !recoveredCore.updateAvailable(8)
            && !recoveredCore.updateAvailable(7), "TCP recovery is a real revision update without a downgrade");
        Module.Status explicit = Module.parseStatus("version=0.0.2\nrevision=1\nstate=running\ncontrol=1\n");
        require(!explicit.updateAvailable(1) && explicit.updateAvailable(2), "independent functional revision");
        Module.Status validating = Module.parseStatus("version=0.0.3\nrevision=2\nstate=running\ncontrol=1\nvalidate=1\n");
        Module.Status replacing = Module.parseStatus("state=running\nreplace_profile=1\n");
        require(!validating.replaceProfile && replacing.replaceProfile, "staged restart is capability-gated");
        require(!explicit.validate && validating.validate && !validating.updateAvailable(2), "preflight uses advertised capability");
        require(!fresh.updateAvailable(1), "missing module uses first-install flow instead of update warning");
        Module.Status unknown = Module.parseStatus("version=9.0.0\nstate=running\ncontrol=1\n");
        require(!unknown.updateAvailable(1), "unrecognized version string alone does not force reinstall");
        require(!active.hotspot && !active.hotspotEnabled, "older modules do not advertise hotspot commands");
        Module.Status sharing = Module.parseStatus("state=running\nhotspot=1\nhotspot_enabled=1\nhotspot_state=active\nrevision=5\n");
        require(sharing.hotspot && sharing.hotspotEnabled && sharing.hotspotState.equals("active")
            && !sharing.updateAvailable(5), "hotspot capability, setting and active state");
        require(Module.parseStatus("state=running\nhotspot_state=untrusted\n").hotspotState.equals("off"),
            "unknown hotspot state is not shown verbatim");
        require(Module.parseStatus("state=running\nhotspot_state=active_ipv4\n").hotspotState.equals("active_ipv4"),
            "kernels without NAT66 advertise IPv4 sharing");
        String facts = "state=running\nenabled=1\nhealth=1\ncore_running=1\ntun4=1\ntun6=1\ncontroller_ready=1\n";
        Module.Status ready = Module.parseStatus(facts + "notification_recovery=1\nnotification_enabled=1\n");
        require(ready.running() && ready.active() && ready.runtime.notificationRecovery() && ready.runtime.notificationEnabled(),
            "shared ready phase and notification recovery capability");
        String session = "00000000-0000-0000-0000-000000000001:123:456";
        String delayFacts = facts + "revision=43\ncore_session=" + session + "\n";
        require(!Module.parseStatus(delayFacts).verifiedDelayErrors()
            && !Module.parseStatus(facts + "revision=43\nrust_standalone=1\n").verifiedDelayErrors()
            && Module.parseStatus(delayFacts + "rust_standalone=1\n").verifiedDelayErrors(),
            "compatible builds sharing a revision cannot supply negative evidence");
        Module.Status identified = Module.parseStatus(facts + "notification_recovery=1\nnotification_heartbeat=1\ncore_session=" + session + "\n");
        require(identified.runtime.coreSession().equals(session) && identified.runtime.notificationHeartbeat(),
            "verified runtime snapshots include the session and independent heartbeat capability");
        require(ready.runtime.coreSession().isEmpty() && !ready.runtime.notificationHeartbeat(),
            "older modules keep legacy snapshots and heartbeats");
        String webRtc = "webrtc_filter=1\n";
        Module.WebRtcStatus enabling = Module.parseStatus(facts + webRtc + "webrtc_configured=1\n").webRtc;
        Module.WebRtcStatus disabling = Module.parseStatus(facts + webRtc + "webrtc_active=1\n").webRtc;
        Module.WebRtcStatus applied = Module.parseStatus(facts + webRtc + "webrtc_configured=1\nwebrtc_active=1\n").webRtc;
        Module.WebRtcStatus scoped = Module.parseStatus(facts + "webrtc_app_rules=1\nwebrtc_rule_count= 2\n"
            + "webrtc_configured=1\nwebrtc_active=1\nwebrtc_pending=1\n").webRtc;
        require(scoped.rules() && scoped.ruleCount() == 2 && scoped.needsRestart(true),
            "an enabled-to-enabled change in app rules still requires restart");
        Module.WebRtcStatus scopedEmpty = Module.parseStatus(facts + "webrtc_app_rules=1\nwebrtc_configured=1\n").webRtc;
        require(scopedEmpty.rules() && !scopedEmpty.active() && !scopedEmpty.needsRestart(true),
            "enabled with no app rules does not capture traffic or require restart");
        require(!ready.webRtc.available() && !Module.parseStatus(facts + "webrtc_active=1\n").webRtc.active(),
            "older modules never report WebRTC filtering");
        require(enabling.needsRestart(true) && disabling.needsRestart(true) && !enabling.needsRestart(false),
            "both changes are pending only for an active session");
        require(applied.active() && !applied.needsRestart(true), "matching session is applied");
        require(!Module.parseStatus("state=stopped\n" + webRtc + "webrtc_active=1\n").webRtc.active(),
            "stale session marker is ignored while stopped");
        require(Module.parseStatus(facts.replace("tun4=1\n", "")).phase() == Module.Phase.DEGRADED,
            "state file alone cannot claim routes are ready");
        require(Module.parseStatus(facts.replace("tun6=1\n", "tun6_required=1\n")).phase() == Module.Phase.DEGRADED,
            "IPv6 upstream requires a working IPv6 TUN route");
        require(Module.parseStatus(facts.replace("tun6=1\n", "")).running(), "IPv4-only and older modules remain usable");
        Module.Status degraded = Module.parseStatus(facts + "protection_armed=1\nprotection_degraded=1\ntraffic_summary=1\n");
        require(!degraded.protectionArmed && degraded.runtime.protectionDegraded() && degraded.runtime.trafficSummary(),
            "failed protection verification overrides an ownership marker; traffic summary is capability-gated");
        require(!degraded.runtime.appTraffic() && !Module.parseStatus(facts + "app_traffic=1\n").runtime.appTraffic()
            && Module.parseStatus(facts + "traffic_summary=1\napp_traffic=1\n").runtime.appTraffic(),
            "application traffic requires both summary and application counters capabilities");
        require(Module.parseStatus(facts.replace("controller_ready=1\n", "")).phase() == Module.Phase.DEGRADED,
            "controller readiness is distinguished");
        require(Module.parseStatus(facts.replace("state=running", "state=waiting_network")).phase() == Module.Phase.WAITING_NETWORK,
            "waiting network remains an active stoppable session");
        require(Module.parseStatus(facts.replace("state=running", "state=stopped")).phase() == Module.Phase.ORPHANED,
            "orphaned core cannot be shown stopped");
        Module.Status traffic = Module.parseStatus(facts + "hotspot=1\nhotspot_enabled=1\nhotspot_state=active_ipv4\nhotspot_sent=50\nhotspot_received=12\n");
        require(traffic.runtime.hotspotReceived() == 12 && traffic.hotspotSummary().contains("已检测到热点回包"), "actual reply progress");
        require(Module.parseStatus(facts + "hotspot_reason=https://secret\nhotspot_received=overflow\n").runtime.hotspotReason().equals("none"),
            "status reasons and counters cannot inject arbitrary output");
        String share = "hotspot=1\nhotspot_enabled=1\nhotspot_state=active_ipv4\n";
        Module.Status unguarded = Module.parseStatus(facts + share + "revision=53\n");
        require(!unguarded.hotspotGuard.available() && !unguarded.hotspotGuard.configured()
            && unguarded.hotspotGuardSummary().contains("不支持"), "a revision alone never advertises blocking");
        require(!Module.parseStatus(facts + "hotspot_guard=1\nhotspot_guard_state=ready\n").hotspotGuard.available(),
            "blocking requires hotspot sharing support");
        Module.Status guardOff = Module.parseStatus(facts + share + "hotspot_guard=0\nhotspot_guard_state=off\n");
        require(guardOff.hotspotGuard.available() && !guardOff.hotspotGuard.configured() && !guardOff.hotspotBlocked()
            && guardOff.hotspotGuardSummary().contains("可能直接联网"), "blocking is off by default and says what that means");
        Module.Status guarded = Module.parseStatus(facts + share + "hotspot_guard=1\nhotspot_guard_state=ready\n");
        require(guarded.hotspotGuard.configured() && !guarded.hotspotBlocked() && guarded.hotspotGuardSummary().contains("已就绪"),
            "healthy takeover is not reported as an outage");
        String halted = "state=stopped\nenabled=1\nhealth=1\n" + share + "hotspot_guard=1\nhotspot_guard_state=";
        require(Module.parseStatus(halted + "ready\n").hotspotBlocked()
            && Module.parseStatus(halted + "ready\n").hotspotGuardSummary().contains("已断网"), "stopped TUN explains offline clients");
        for (String state : new String[] {"waiting", "error", "https://secret"}) {
            Module.Status incomplete = Module.parseStatus(halted + state + "\n");
            require(!incomplete.hotspotBlocked() && !incomplete.hotspotGuardSummary().contains("就绪")
                && !incomplete.hotspotGuardSummary().contains("secret"), "incomplete blocking is never shown as protection: " + state);
        }
        require(!Module.parseStatus(halted + "partial\n").hotspotBlocked()
            && Module.parseStatus(halted + "partial\n").hotspotGuardSummary().contains("仍可能直接联网"), "one protected family is not enough");
        require(!Module.parseStatus(halted.replace("hotspot_enabled=1", "hotspot_enabled=0") + "off\n").hotspotBlocked(),
            "blocking without sharing leaves clients online");
        require(Module.commandFailure(Module.Command.HOTSPOT_GUARD_ON, "Cannot install hotspot blocking rules.").getMessage().contains("未开启")
            && Module.commandFailure(Module.Command.HOTSPOT_GUARD_OFF, "Hotspot proxy is busy. Try again.").getMessage().contains("稍后重试"),
            "blocking failures are explained");
        require(Module.commandFailure(Module.Command.HOTSPOT_GUARD_ON, "Hotspot blocking requires the native component.").getMessage()
            .contains("native component"), "other failures keep their cause");
        for (String invalid : new String[] {"", "permission denied", "state=unexpected\n"}) {
            try { Module.parseStatus(invalid); throw new AssertionError("invalid state accepted"); }
            catch (IOException expected) { }
        }
        System.out.println("PASS: module status, legacy compatibility, independent revisions, real updates and no downgrade.");
    }

    private static void checkStandaloneUpdates() throws IOException {
        var release = new BundledModule.Info("1.3.3", 55, 45, true, true, "1.3.7", 49, "c".repeat(64));
        var test = new BundledModule.Info("1.3.7-test", 59, 49, true, true, "1.3.7", 49, "d".repeat(64));
        String base = "state=stopped\nenabled=1\nrust_standalone=1\n";
        String sk = base + "app_managed=1\nruntime_capabilities=rust,multi-subscription\n";
        for (int revision = 45; revision <= 48; revision++) {
            String value = "revision=" + revision + "\n";
            var installed = Module.parseStatus(sk + value);
            require(release.canStageSplit(installed, true) && release.offersUpdate(installed)
                && !release.canStageSplit(installed, false) && !release.canStageSplit(Module.parseStatus(base + value), false),
                "only standalone can update in place from r" + revision);
        }
        var live = Module.parseStatus(sk.replace("stopped", "running") + "revision=48\ncore_running=1\nsystem_dns=off\n");
        require(live.split == null && live.functionalRevision() == 48 && live.mixed && release.offersUpdate(live),
            "system DNS status alone does not imply split layout");
        require(Module.parseStatus(sk + "system_dns=off\nruntime_revision=48\n").split.repair(),
            "incomplete split metadata still requires repair");
        require(!release.canStageSplit(Module.parseStatus(sk + "revision=49\n"), true)
            && release.offersUpdate(Module.parseStatus(base + "app_managed=1\nrevision=49\n")),
            "same revision only upgrades a missing capability");
        var olderRuntime = new BundledModule.Info("1.3.7", 59, 49, true, true, "1.3.5", 47, "c".repeat(64));
        require(!olderRuntime.canStageSplit(live, true) && !olderRuntime.offersUpdate(live),
            "a newer bootstrap cannot downgrade a standalone runtime");
        require(!release.canStageSplit(Module.parseStatus(sk + "revision=48\npending=next\n"), true)
            && !release.canStageSplit(Module.parseStatus(sk.replace("enabled=1", "enabled=0") + "revision=48\n"), true)
            && !release.canStageSplit(Module.parseStatus(sk.replace("rust_standalone=1", "") + "revision=48\n"), true)
            && !release.canStageSplit(Module.parseStatus(base + "revision=44\n"), true),
            "pending, disabled, non-Rust and manager installations block standalone updates");
        require(release.canStageSplit(Module.parseStatus(base + "revision=44\n"), false)
            && !release.canStageSplit(Module.parseStatus(base + "revision=41\n"), false)
            && !test.canStageSplit(Module.parseStatus(sk + "revision=44\n"), true)
            && test.canStageSplit(Module.parseStatus(sk + "revision=44\nmigration_lab=1\n"), true)
            && !test.canStageSplit(Module.parseStatus(sk + "revision=48\nmigration_lab=1\n"), true),
            "legacy manager migration and test package restrictions are preserved");
    }

    private static void checkAutoApply() throws IOException {
        String tx = "a".repeat(64);
        String otherTx = "f".repeat(64);
        String attempt = "9".repeat(64);
        var bundle = new BundledModule.Info("1.3.11", 63, 53, true, true, "1.3.11", 53, "c".repeat(64));
        String base = "layout=split-v1\nbootstrapApi=1\nrevision=52\nsplit_live=1\nenabled=1\n"
            + "bootstrap_id=" + "e".repeat(64) + "\nruntime_revision=52\nselected_id=" + "b".repeat(64) + "\n"
            + "candidate_revision=53\ncandidate_id=" + "c".repeat(64) + "\n"
            + "update_phase=prepared\ntransaction_id=" + tx + "\n";
        Module.Status runningPrepared = Module.parseStatus(base + "state=running\ncore_running=1\nrunning_revision=52\n");
        Module.Status hotspotPrepared = Module.parseStatus(base + "state=running\ncore_running=1\nrunning_revision=52\nhotspot_enabled=1\n");
        Module.Status stoppedPrepared = Module.parseStatus(base + "state=stopped\n");
        Module.Status pendingPrepared = Module.parseStatus(base + "state=running\ncore_running=1\nrunning_revision=52\npending=1.3.11\n");
        Module.Status replacedTx = Module.parseStatus(base.replace(tx, otherTx) + "state=running\ncore_running=1\nrunning_revision=52\n");

        require(SplitActions.canApplyLive(runningPrepared)
            && !SplitActions.canApplyLive(hotspotPrepared)
            && !SplitActions.canApplyLive(stoppedPrepared)
            && !SplitActions.canApplyLive(null), "live apply requires running split core without hotspot");

        var liveControls = SplitActions.controls(runningPrepared, bundle, true, false, 0);
        require(liveControls.primary() == SplitActions.Action.APPLY
            && liveControls.more().equals(java.util.List.of(SplitActions.Action.CANCEL)),
            "prepared running runtime exposes APPLY as primary");
        var hotspotControls = SplitActions.controls(hotspotPrepared, bundle, true, false, 0);
        require(hotspotControls.primary() == null
            && hotspotControls.more().equals(java.util.List.of(SplitActions.Action.CANCEL)),
            "hotspot sharing keeps prepared runtime deferred");

        var runningReceipt = new RuntimeTaskStatus(tx, attempt, "running", "unpacking", "none", "", "");
        var preparedReceipt = new RuntimeTaskStatus(tx, attempt, "done", "done", "none", "prepared", "none");
        var failedReceipt = new RuntimeTaskStatus(tx, attempt, "failed", "failed", "validation", "", "");
        var interruptedReceipt = new RuntimeTaskStatus(tx, attempt, "interrupted", "unpacking", "none", "", "");
        var otherReceipt = new RuntimeTaskStatus(otherTx, attempt, "done", "done", "none", "prepared", "none");

        // M18: the worker can return while no Activity is observing the receipt.
        var request = new SplitActions.AutoApplyRequest();
        request.submitted(tx, true, runningReceipt, 100);
        require(request.current(tx, 500).equals(tx)
            && SplitActions.nextAutoApply(request.current(tx, 600), preparedReceipt, runningPrepared, bundle)
                == SplitActions.AutoApply.APPLY, "foreground observer resumes the worker's request");
        require(!request.consume(otherTx) && request.consume(tx) && !request.consume(tx)
            && request.current(tx, 700).isEmpty(), "only matching task can consume once");
        require(SplitActions.shouldChain(SplitActions.Action.UPDATE, true, runningPrepared)
            && !SplitActions.shouldChain(SplitActions.Action.UPDATE, true, hotspotPrepared)
            && !SplitActions.shouldChain(SplitActions.Action.UPDATE, true, stoppedPrepared)
            && !SplitActions.shouldChain(SplitActions.Action.UPDATE, false, runningPrepared)
            && !SplitActions.shouldChain(SplitActions.Action.RETRY, true, runningPrepared), "fresh submit state gates chaining");
        request.submitted(tx, true, preparedReceipt, 100);
        require(request.current(tx, 60_100).equals(tx) && request.current(tx, 60_101).isEmpty(),
            "already prepared receipt keeps original deadline across recreation");
        require(request.takeTimeout(tx) && !request.takeTimeout(tx), "timeout reported only once");
        request.submitted(tx, true, runningReceipt, 100);
        require(request.current(otherTx, 101).isEmpty() && request.current(tx, 102).isEmpty(),
            "replacement invalidates previous permission");
        request.submitted(tx, false, preparedReceipt, 100);
        require(request.current(tx, 101).isEmpty(), "prepare-only never arms");
        for (var invalid : java.util.List.of(failedReceipt, interruptedReceipt, otherReceipt)) {
            request.submitted(tx, true, invalid, 100);
            require(request.current(tx, 101).isEmpty(), "unexpected receipt never arms");
        }

        // M21: a slow preparation watched in the foreground must not lose the user's "update and apply".
        var slow = new SplitActions.AutoApplyRequest();
        slow.submitted(tx, true, runningReceipt, 100);
        slow.observe(otherTx, 50_000);
        slow.observe(tx, 50_000);
        require(slow.current(tx, 110_000).equals(tx) && slow.current(tx, 110_001).isEmpty(),
            "foreground observation of a running preparation extends the window");
        slow.submitted(tx, true, runningReceipt, 100);
        slow.observe(tx, 60_101);
        require(slow.current(tx, 60_102).isEmpty(), "an expired request is never revived");
        var consent = new SplitActions.AutoApplyRequest();
        consent.submitted(tx, true, runningReceipt, 100);
        require(consent.consume(tx) && consent.consented(tx, 120_000) && !consent.consented(otherTx, 120_000)
            && !consent.consented("", 120_000) && !consent.consented(tx, 100 + SplitActions.AutoApplyRequest.CONSENT + 1),
            "accepted update-and-apply skips the second prompt only for the same candidate, for a bounded time");
        var busyApply = new RuntimeTaskStatus(otherTx, attempt, "failed", "failed", "busy", "", "");
        consent.submitted(otherTx, false, busyApply, 130_000, true);
        require(consent.consented(tx, 140_000) && consent.current(otherTx, 140_000).isEmpty(),
            "a failed apply of the consented candidate keeps one-tap apply");
        var expiring = new SplitActions.AutoApplyRequest();
        expiring.submitted(tx, true, runningReceipt, 100);
        require(expiring.current(tx, 90_000).isEmpty() && expiring.takeTimeout(tx) && expiring.consented(tx, 90_000),
            "the 60 second auto-apply window ends before the 10 minute consent");
        consent.submitted(tx, false, preparedReceipt, 100);
        require(!consent.consented(tx, 200), "prepare-only or a later submission clears consent");
        consent.submitted(tx, true, new RuntimeTaskStatus(tx, attempt, "failed", "failed", "busy", "", ""), 100);
        require(!consent.consented(tx, 200), "a failed preparation grants no consent");

        Module.Status restarting = Module.parseStatus(base + "state=starting\n");
        Module.Status waitingNetwork = Module.parseStatus(base + "state=waiting_network\n");
        Module.Status retrying = Module.parseStatus(base + "state=retrying\n");
        Module.Status coreMissing = Module.parseStatus(base + "state=running\n");
        Module.Status hotspotRestarting = Module.parseStatus(base + "state=starting\nhotspot_enabled=1\n");
        require(SplitActions.nextAutoApply(tx, preparedReceipt, restarting, bundle) == SplitActions.AutoApply.WAIT
            && SplitActions.nextAutoApply(tx, preparedReceipt, waitingNetwork, bundle) == SplitActions.AutoApply.WAIT
            && SplitActions.nextAutoApply(tx, preparedReceipt, retrying, bundle) == SplitActions.AutoApply.WAIT
            && SplitActions.nextAutoApply(tx, preparedReceipt, coreMissing, bundle) == SplitActions.AutoApply.WAIT,
            "a briefly restarting TUN keeps the prepared candidate waiting instead of dropping auto-apply");
        require(SplitActions.nextAutoApply(tx, preparedReceipt, hotspotRestarting, bundle) == SplitActions.AutoApply.STOP,
            "hotspot sharing still stops auto-apply while TUN restarts");

        String live = base + "state=running\ncore_running=1\nrunning_revision=52\n";
        Module.Status dnsStarting = Module.parseStatus(live + "system_dns=starting\n");
        Module.Status dnsReady = Module.parseStatus(live + "system_dns=ready 3\n");
        require(!dnsStarting.split.equals(dnsReady.split) && dnsStarting.split.sameUpdateState(dnsReady.split)
            && !runningPrepared.split.sameUpdateState(replacedTx.split)
            && !runningPrepared.split.sameUpdateState(stoppedPrepared.split)
            && !runningPrepared.split.sameUpdateState(null),
            "resolver health alone does not invalidate a chosen update action");
        require(SplitActions.busy(new RuntimeTaskStatus(tx, attempt, "failed", "failed", "busy", "", ""))
            && !SplitActions.busy(failedReceipt) && !SplitActions.busy(runningReceipt),
            "only a busy lock failure is retried");

        // M19: rollback can select a previous build with the same revision.
        String same = (base + "state=stopped\n").replace("candidate_revision=53", "candidate_revision=52");
        require(Module.parseStatus(base + "state=stopped\nprevious_id=" + "c".repeat(64) + "\n")
            .split.candidateLabel().equals("升级至修订 53"), "reinstall after rollback is an upgrade");
        require(runningPrepared.split.candidateLabel().equals("升级至修订 53")
            && Module.parseStatus(same).split.candidateLabel().equals("切换至修订 52")
            && Module.parseStatus(same + "previous_id=" + "c".repeat(64) + "\n").split.candidateLabel().equals("回退至修订 52")
            && Module.parseStatus(base.replace("candidate_revision=53", "candidate_revision=51") + "state=stopped\n")
                .split.candidateLabel().equals("回退至修订 51"), "candidate direction and target revision");

        require(SplitActions.nextAutoApply(tx, null, runningPrepared, bundle) == SplitActions.AutoApply.WAIT
            && SplitActions.nextAutoApply(tx, runningReceipt, runningPrepared, bundle) == SplitActions.AutoApply.WAIT,
            "in-flight prepare keeps waiting");
        require(SplitActions.nextAutoApply(tx, preparedReceipt, runningPrepared, bundle) == SplitActions.AutoApply.APPLY,
            "completed prepare chains immediately into APPLY when TUN is running without hotspot");
        require(SplitActions.nextAutoApply(tx, preparedReceipt, hotspotPrepared, bundle) == SplitActions.AutoApply.STOP
            && SplitActions.nextAutoApply(tx, preparedReceipt, stoppedPrepared, bundle) == SplitActions.AutoApply.STOP
            && SplitActions.nextAutoApply(tx, preparedReceipt, pendingPrepared, bundle) == SplitActions.AutoApply.STOP
            && SplitActions.nextAutoApply(tx, preparedReceipt, replacedTx, bundle) == SplitActions.AutoApply.STOP,
            "hotspot, stopped TUN, pending manager update or state change stops auto-apply safely");
        require(SplitActions.nextAutoApply(tx, failedReceipt, runningPrepared, bundle) == SplitActions.AutoApply.STOP
            && SplitActions.nextAutoApply(tx, interruptedReceipt, runningPrepared, bundle) == SplitActions.AutoApply.STOP
            && SplitActions.nextAutoApply(tx, otherReceipt, runningPrepared, bundle) == SplitActions.AutoApply.STOP
            && SplitActions.nextAutoApply("", preparedReceipt, runningPrepared, bundle) == SplitActions.AutoApply.STOP,
            "failed, interrupted, mismatched or unarmed receipts never trigger auto-apply");
    }

    private static void require(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
