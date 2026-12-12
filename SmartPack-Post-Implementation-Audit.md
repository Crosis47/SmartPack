# SmartPack Post-Implementation Audit

## 1. Audit Summary & Current Readiness

**Not ready — corrective work required.** The original [SmartPack Codebase Review](SmartPack-Codebase-Review.md) explicitly names `8ca7061bcf127b31ad024a72abd2132b3c5e1691` as its baseline, and its addition at `d91c06efa47cf50c05f25230774f01b063c6e9c4` changed only that report. The audit target was that `master` HEAD plus the working tree with no staged changes, 13 substantive tracked edits, 10 CRLF-only tracked edits and the untracked `PackRule.java` and `PaperChestOpener.java`. The current candidate passed the four supported runtime runs, including both Bedrock providers, while focused checks exposed invalid configuration activation, a broken file link during migration, and an automatic pack that proceeded after its nearby table disappeared. The client and protection-plugin gate and GitHub-hosted release-workflow verification remain open.

**Audit findings** · P0 0 · P1 2 · P2 2 · P3 0  
**Attribution** · 1 confirmed regression · 0 confirmed new patch-induced defects · 2 confirmed unresolved original findings · 1 validation gap  
**Plan** · 2 PATCH tasks · 1 TEST task

- **PASS — build and packaging.** In a disposable source copy, ran `mvn -o -B -ntp "-Dmaven.repo.local=$repoCache" "-Dpaper.api.version=$api" clean verify` with Temurin 26.0.2.1 and `$repoCache` pointing to the checkout's `.mvn/repository`. All three API pins passed (`1.21.11-R0.1-SNAPSHOT`, `26.1.2.build.53-stable`, `26.3.build.222-stable`). Each compiled 10 production and 4 probe sources. Maven ran no standalone tests. Packaged the server probe separately with `jar --create --file compatibility-probe.jar -C target/test-classes .`.
- **PASS — runtime matrix.** Ran the unchanged probe with the same 26.3-built `smartpack-2.2.0.jar` (SHA-256 `5b40990020729539603cd2b2a4149ca2fdc2d7477c6af4fef7ff3945e76e9b10`) in fresh loopback Paper worlds with `java -Xms256M -Xmx768M -XX:ActiveProcessorCount=3 -Dsmartpack.compatibility.requireBedrockProviders=true -jar server.jar --nogui --noconsole` for the provider run and the property set to `false` on plain Paper. Paper 1.21.11-132 on Temurin 21.0.13.1 and Paper 26.1.2-74 and 26.3-273 on Temurin 25.0.5.1 each logged 305 assertion/group PASS markers plus the terminal PASS, with the expected provider skip. Paper 26.3-227 on Temurin 25.0.5.1 logged 311 such markers plus the terminal PASS, including codec and button checks for the checksummed Geyser-Spigot 2.12.1-1305 and Floodgate 2.2.5-141 fixtures. Removing either required provider yielded the expected probe FAIL marker despite a zero server process exit, which the workflow checks explicitly.
- **PASS — config, persistence and release-script safeguards within tested scope.** A separate malformed startup preserved the file byte-for-byte and disabled SmartPack. The Windows migration write-failure assertions executed, and a Paper 26.3 restart with `-Dsmartpack.compatibility.restart=true` read the recovered SQLite preference and exclusions from the same disposable database. `actionlint 1.7.12`, YAML parsing, `bash -n` and local execution of the workflow evidence checks passed. The dry run accepted matching records and rejected missing provider evidence, stale attempts, wrong candidate SHA and wrong digests. The existing `tmp/smartpack-release-validation-final` records corroborate the resolution paths for the same source and workflow text using a synthetic 2.2.1 candidate.
- **FAIL — focused audit cases.** A disposable `pack reload` logged an invalid crafting-table mode and returned success. A 21-to-22 migration on NTFS replaced the `config.yml` directory entry and left its former hard-linked twin on version 21. A temporary probe extension on plain Paper 26.3 logged `packed=true retainedSkip=false` after the only nearby table was removed during the queued delay. These results are detailed in their assigned tasks.
- **NOT RUN — release environment and filesystem limit.** The client and protection-plugin checkpoint and a GitHub-hosted candidate run remain open. Windows denied symlink creation to the audit account, so linked-file reproduction covered hard links. Range probes counted 515 lookups at radius 5 and 2,109 at the clamp of 8. No representative tick timings were measured.

## 2. Original Finding Verification

All IDs in this section are historical.

- **Verified resolved (14).** Original P1-04, P1-05, P1-06, P1-07, P2-02, P2-03, P2-04, P2-05, P2-07, P2-08, P3-01, P3-02, P3-03, P3-04.
- **Implemented — validation pending (3).** Original P1-01 and P1-02 passed server-side chest and view checks. Real controls and protection integration remain at GATE-01. Original P1-08 passed the local gate and checksum checks. The hosted path on a fixed release revision remains under audit P1-02 and TEST-01.
- **Partially resolved (3).** Original P1-03 and P2-01 now preserve malformed and newer files and avoid unnecessary rewrites. Valid YAML with invalid modes and migration of linked files still need PATCH-01 (audit P1-01 and P2-01). Original P2-06 binds work to the original session and retries busy pickups within bounds. The nearby trigger still needs an execution-time spatial check in PATCH-02 (audit P2-02).
- **Other statuses (0).** Unresolved 0 · Intentionally deferred or superseded 0 · Unable to verify 0.

The working tree contains substantive work for all eight original PATCH tasks. The original cleanup is present in source. Packing uses the new result shapes, the row-at-a-time exclusion writer is gone, unchanged tooltip refreshes skip writes, and dev and stable workflows no longer restore the home-directory Maven cache. Local artifacts support earlier implementation checks, including a synthetic version bump. Execution of the original TEST-01 as a complete release checkpoint remains unverified. This audit independently passed its runnable minimum-Java matrix and restarted storage check. GATE-01 and the final release revision still need evidence.

## 3. Corrective Implementation Plan

Default model **GPT6.2 Sol** if available in Codex. Run in table order in one checkout.

| Order / task | Objective | Finding IDs | Requires / gates | Effort | Codex chat |
|---|---|---|---|---|---|
| 1 / PATCH-01 | Preserve usable config and linked file layouts | P1-01, P2-01 | — | High | New |
| 2 / PATCH-02 | Revalidate delayed crafting-table triggers | P2-02 | — | Medium | New |
| 3 / TEST-01 | Verify the integrated release candidate | P1-02 | PATCH-01, PATCH-02, GATE-01 for release readiness | Medium | New |

### PATCH-01 — Preserve usable config and linked file layouts

- **P1-01 (Unresolved original finding, confirmed, Original P1-03)** — `SmartPack.validateConfig` logs unknown mode strings and accepts the candidate anyway. Paper 26.3 returned “SmartPack config reloaded” with an invalid requirement mode that `PackCommand.getCraftingRequirementState` subsequently rejects. An invalid activation mode can also fall back to `COMMAND` and reach online item cleanup. [SmartPack.java](src/main/java/crosis47/minecraft/smartpack/SmartPack.java#L914) · [PackCommand.java](src/main/java/crosis47/minecraft/smartpack/commands/PackCommand.java#L1353)
- **P2-01 (Regression, confirmed, Original P2-01)** — The prior Bukkit save wrote through the existing file via `FileOutputStream`. The staged rename now detaches `config.yml` from an NTFS hard link, so an administrator editing the managed copy may unknowingly change a file SmartPack no longer reads. The audit verified that both paths initially identified the same file, then only `config.yml` migrated to version 22. [SmartPack.java](src/main/java/crosis47/minecraft/smartpack/SmartPack.java#L843)

**Model** · GPT6.2 Sol — High

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. Verify src/main/java/crosis47/minecraft/smartpack/SmartPack.java already stages a strict YAML load, rejects unreadable and newer files, materializes migrations, writes via a temporary sibling and atomic move, and keeps the last valid live state when loading fails. Preserve these safeguards. Use the current implementation if already corrected and stop on material conflicts. Use synthetic data in disposable Paper only.

In SmartPack.loadPluginConfig, validateConfig, validateActivationMode, validateCraftingTableMode and tryReloadPluginConfig, reject explicitly invalid runtime modes before migration writes, publication of the candidate config/catalog, recipe replacement, or online player item cleanup. The observed defect is that /pack reload reports success for a valid YAML file containing an unknown crafting_table_mode while PackCommand.getCraftingRequirementState subsequently rejects packing. An invalid activation.mode falls back to COMMAND and can remove SmartPacker items. Use the same supported values and normalization as the activation and requirement consumers. Preserve bundled defaults for absent keys, the established policy on newer schema versions and warning/disable behavior for individual optional pack rules. Return reload failure with the actionable field and problem in the log. At startup an unusable config disables SmartPack and leaves the bytes as supplied. Checking these known modes need not turn every harmless warning into a fatal error.

In SmartPack.readConfigFile and writeConfigFile, account for link identity before an atomic migration replaces the path. The old Bukkit save wrote through existing links. The current code splits a real NTFS hard link and silently leaves the administrator's managed name on the old file. Preserve a supported link layout safely or clearly refuse the write before publication, leaving both paths and the last valid configuration intact. An unchanged valid file should still load. Keep regular-file migration atomic and retain detection of concurrent edits. A hard-linked inode cannot be updated by renaming just one link. Where the filesystem provider cannot reliably expose hard-link identity without disproportionate dependencies, record that exact support limitation, document how to prepare a backed-up standalone config before upgrading on that platform, and verify that path. Do not silently claim portable hard-link detection, add an unsafe in-place overwrite, or add a native dependency solely for this corner case. Verify and document symlink handling separately because the link can ordinarily be identified by Java. Limit documentation changes to config behavior and operator action in README.md.

Extend the existing config checks in CompatibilityProbe and PackRecipeProbe. Assert failure status, the named diagnostic, unchanged bytes and preserved prior runtime settings, catalog, SmartPacker recipe and items for invalid activation and crafting-table modes. Cover startup refusal, successful recovery, no-op reload, supported spelling/case and defaults, newer file preservation, write failure and current v17 overrides/container migration. In a disposable supported filesystem check the actual link identity and both file contents after either safe success or refusal. Cover routine 21-to-22 migration of an independent file and an unchanged valid config. Record platform-dependent gaps explicitly. Build with powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify and run the existing separately packaged Paper probe. Keep Maven on .mvn/repository.

Verify prerequisites and current code; stop on blockers. Preserve unrelated behavior, reuse relevant context and existing tests, and default to one agent.
Report briefly:
- What Changed & Why It Matters: Explain what was wrong, what is better now, and why the improvement matters to someone with no programming knowledge. Use short, benefit-oriented statements. Focus exclusively on practical outcomes such as improved security, reliability, performance, usability, compatibility, or maintainability. Do not describe implementation mechanisms or use programming jargon. Reserve all technical details for Changed Files. For validation-only work, explain what confidence the results provide and what remains uncertain.
  Format as a bold section heading followed by short bullets: `- **Benefit:** Plain-language outcome and why it helps.` Use specific benefit labels (e.g., Better reliability), only for applicable outcomes; omit technical details and unsupported claims. Use the same style for validation-only results.
- Changed Files: Group related technical changes; state if none.
- Validation: PASS, FAIL or NOT RUN, including meaningful skips and gaps.
- Reviewer Actions: Outstanding targeted checks (setup, action, expected result) and required manual steps.
- Exceptions: Skipped, failed, partial or deviated work and why.
Distinguish verified results from expected benefits. Omit empty sections, repetition, diffs and logs.
```

### PATCH-02 — Revalidate delayed crafting-table triggers

- **P2-02 (Unresolved original finding, confirmed, Original P2-06)** — `PackCommand.canRunAutoPack` rechecks the crafting trigger's configuration and mode, but it never checks that the player is still near a loaded table. After a table was removed, the queued run used the small-recipe bypass, converted items and consumed a next-run exclusion. The earlier implementation also lacked this delayed recheck. [PackCommand.java](src/main/java/crosis47/minecraft/smartpack/commands/PackCommand.java#L1155)

**Model** · GPT6.2 Sol — Medium

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. Inspect PackCommand.java in src/main/java/crosis47/minecraft/smartpack/commands, specifically onPlayerMove, onBlockPlace, queueAutoPack, runQueuedAutoPack, canRunAutoPack, startPack, continuePackExecution and the CraftingRequirementState / isNearCraftingTable helpers. Verify the checkout already binds queued and settling work to the original Player, coalesces triggers, has one bounded follow-up for a busy request, and clamps the loaded-chunk sphere to 0–8. If the sequence is already fixed, verify and report the behavior.

Fix the execution-time validity check for a request sourced only from a crafting-table entry or placement. On queue execution, including a wake-up after a busy run or cooldown, require the original session to still satisfy the relevant nearby-table condition in its current world. Table removal or leaving the range invalidates that reason before the pack advances cooldown, consumes next-run exclusions, mutates inventory or reports completion. Use the same sphere and boundary rules as the requirement checks and avoid an extra equivalent scan in the same evaluation. Revalidate a continuing table-sourced automatic run when needed using current state. If the request also has a still-enabled independent pickup or join reason, keep that valid work. Maintain the small-recipe bypass for eligible manual runs and independent automatic triggers. Preserve preference and permission checks, session ownership, configured delays, timing for valid triggers, existing container eligibility, and bounded follow-ups. Avoid global caching of a table result across ticks.

Use the nearby-table fixture in CompatibilityProbe and the real scheduler/session checks in SmartPackerProbe. Reproduce a queued nearby entry followed by a table removal or a move outside its range, with inventory that would succeed through the small-recipe bypass and a queued next-run exclusion. Assert no conversion, no cooldown advance and retained exclusion for that stale reason. Exercise the placement wake-up, positive boundary/liveness, a still-valid coalesced pickup, and the busy/reconnect/duplicate cases. Verify table replacement/removal is visible without forcing chunk loads. Run clean verify via .mvn/Invoke-Maven.ps1 with .mvn/repository, and run the existing Paper server probe in a disposable world. Keep this change within automatic scheduling and nearby eligibility checks.

Verify prerequisites and current code; stop on blockers. Preserve unrelated behavior, reuse relevant context and existing tests, and default to one agent.
Report briefly:
- What Changed & Why It Matters: Explain what was wrong, what is better now, and why the improvement matters to someone with no programming knowledge. Use short, benefit-oriented statements. Focus exclusively on practical outcomes such as improved security, reliability, performance, usability, compatibility, or maintainability. Do not describe implementation mechanisms or use programming jargon. Reserve all technical details for Changed Files. For validation-only work, explain what confidence the results provide and what remains uncertain.
  Format as a bold section heading followed by short bullets: `- **Benefit:** Plain-language outcome and why it helps.` Use specific benefit labels (e.g., Better reliability), only for applicable outcomes; omit technical details and unsupported claims. Use the same style for validation-only results.
- Changed Files: Group related technical changes; state if none.
- Validation: PASS, FAIL or NOT RUN, including meaningful skips and gaps.
- Reviewer Actions: Outstanding targeted checks (setup, action, expected result) and required manual steps.
- Exceptions: Skipped, failed, partial or deviated work and why.
Distinguish verified results from expected benefits. Omit empty sections, repetition, diffs and logs.
```

### TEST-01 — Verify the integrated release candidate

- **P1-02 (Validation gap, Original P1-01, P1-02 and P1-08)** — Server-side probes and a local workflow dry run passed. The patched release revision still needs a repeatable artifact record, real Java and Bedrock controls with a protection plugin, and evidence of the hosted compatibility path. [Original manual gate](SmartPack-Codebase-Review.md#3-outstanding-reviewer-actions--risks) · [Stable release workflow](.github/workflows/release.yml#L114)

**Model** · GPT6.2 Sol — Medium

**Testing Prompt — Start a fresh Codex chat**

```text
Validate the corrected SmartPack checkout independently. This is validation only. Do not modify tracked production code, tests or workflows, change Git history, push, deploy to a shared server, or publish anything. Review the current diffs and verify the prerequisites in code. SmartPack.loadPluginConfig must reject invalid activation and crafting-table modes before writes or live changes, preserve or explicitly refuse recognized linked migrations and document any filesystem limit. PackCommand must drop a stale crafting-table-only trigger before inventory, cooldown or next-run exclusion changes while retaining a valid coalesced pickup. If either localized correction is absent or a previous failure remains, report it and the narrowest revalidation needed. Use only disposable worlds, fixtures, local clients and synthetic data.

Build with JDK 25 or a supported newer JDK using the checkout's .mvn/repository. Compile against Paper APIs 1.21.11-R0.1-SNAPSHOT, 26.1.2.build.53-stable and 26.3.build.222-stable. Build the production JAR against the default 26.3 pin and package CompatibilityProbe separately. Run the same production checksum on disposable Paper 1.21.11 with Java 21, and on Paper 26.1.2 and 26.3 with Java 25. For the extra provider run use Paper 26.3 build 227, loopback Geyser-Spigot 2.12.1 build 1305 and Floodgate 2.2.5 build 141 with the SHA-256 pins in compatibility.yml. Verify both providers' codec and callback assertions, and verify required-provider failure if either is missing. Check terminal probe FAIL and PASS markers as well as exit codes. Record exact Paper/Java builds, checkout revision and fingerprint if dirty, artifact digest, expected skips and meaningful counts.

Use CompatibilityProbe, PackRecipeProbe, ExclusionMenuProbe and SmartPackerProbe. Verify the new mode and link cases along with regular/legacy config migration, malformed-file recovery, preserved recipes and player settings, safe/inactive recipe definitions, stack and component preservation, all-or-nothing capacity and read-only feedback. Check the SQLite retry with the latest edits, then restart against the same fixture database using -Dsmartpack.compatibility.restart=true. Check staged Apply/Cancel, stable slots across reload, captured next-run skips, both stale table reasons and a valid coalesced pickup, reconnect and item cooldown, chunk/height bounds, and allowed or denied current-view chest paths with synthetic data. Distinguish a documented unsupported filesystem case from a passing link behavior.

Validate .github/workflows/compatibility.yml, release.yml and dev-release.yml with actionlint and shell checks. Exercise the version-bump, pushed-tag and manual existing-tag resolution paths in a read-only or synthetic dry run. Check that publication depends on successful exact-candidate verification, and that missing records, mismatched SHA or checksum and stale attempt evidence stop publication. On an already available authorized candidate ref, use the GitHub-hosted Paper Compatibility workflow for artifact provenance without invoking Release. If no such ref or runner is available, exercise the same scripts with the local artifact and synthetic mismatches and explicitly report hosted evidence as NOT RUN. Never create a publish event to validate a gate.

GATE-01 is the release checkpoint for the tested JAR with real Java and Bedrock clients and a protection integration on isolated Paper. Require recorded evidence for allowed chest opens/packing and denied chest contents, stale-view handling, Java item controls and Bedrock form and fallback, exclusion editing, pickup auto-pack and cooldown readiness. Automated results cannot pass the client gate. The local test work can finish while reviewer evidence is pending. Report release readiness separately from each check.

Reassess whether to repeat the comprehensive review. Choose NO if the localized fixes pass, the required gates are satisfied, and no credible systemic problems remain. Choose NOT YET when specific runtime evidence, a localized fix or a gate is still outstanding. Choose YES only when systemic issues, broad contract changes or widespread incomplete corrections make targeted checks inadequate. Give confidence and the narrowest next action. Do not start another review.

Verify prerequisites and current code; stop on blockers. Preserve unrelated behavior, reuse relevant context and existing tests, and default to one agent.
Report briefly:
- What Changed & Why It Matters: Explain what was wrong, what is better now, and why the improvement matters to someone with no programming knowledge. Use short, benefit-oriented statements. Focus exclusively on practical outcomes such as improved security, reliability, performance, usability, compatibility, or maintainability. Do not describe implementation mechanisms or use programming jargon. Reserve all technical details for Changed Files. For validation-only work, explain what confidence the results provide and what remains uncertain.
  Format as a bold section heading followed by short bullets: `- **Benefit:** Plain-language outcome and why it helps.` Use specific benefit labels (e.g., Better reliability), only for applicable outcomes; omit technical details and unsupported claims. Use the same style for validation-only results.
- Changed Files: Group related technical changes; state if none.
- Validation: PASS, FAIL or NOT RUN, including meaningful skips and gaps.
- Reviewer Actions: Outstanding targeted checks (setup, action, expected result) and required manual steps.
- Exceptions: Skipped, failed, partial or deviated work and why.
Distinguish verified results from expected benefits. Omit empty sections, repetition, diffs and logs.
```

## 4. Outstanding Reviewer Actions & Risks

- **GATE-01 · release blocker.** After the corrected candidate passes automated TEST-01, run that exact JAR in isolated Paper with a representative protection plugin and connect one Java and one Bedrock player through the intended Geyser/Floodgate setup. Use disposable inventories. Check `/pack chest`, Java's inventory gesture, and the Bedrock menu and fallback. Confirm an allowed single chest and an allowed double chest each open and pack with the expected totals, and a denied open or a closed or replaced view leaves the prior chest unchanged. Check Apply and Cancel, one valid pickup-driven pack and the visible cooldown ready state. Record candidate SHA, JAR digest, versions, routes and results. Keep publication on hold if a required control fails or evidence is absent.
- **Hosted workflow.** TEST-01 can establish the decision logic locally. Release readiness requires evidence for the final candidate from the hosted compatibility path. Use an already authorized candidate ref and the non-publishing workflow. Avoid a version-bump or tag-push trigger while GATE-01 is pending.

## 5. Final Recommendation — Repeat the Initial Comprehensive Review?

**NOT YET — Targeted follow-up only.** Confidence **High** that the confirmed failures are localized to configuration acceptance, linked-file migration and queued table eligibility. The minimum-Java matrix and dependency checks passed, and the remaining client and hosted checks have concrete entry points. Run PATCH-01, PATCH-02 and TEST-01, then close GATE-01 on the verified artifact. Shift to **NO** after those checks pass. Reconsider a comprehensive review if independent integrated failures expose a shared inventory, persistence or release contract problem that the targeted plan cannot isolate.
