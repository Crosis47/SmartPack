# SmartPack Codebase Review

## 1. Review Summary

SmartPack’s single-module Paper plugin builds and passes its compatibility probes, with material risks around chest authorization, recipe execution, item data and preference persistence. The review covered `master` at `8ca7061bcf127b31ad024a72abd2132b3c5e1691` with 15 unstaged line-ending-only changes, confirmed by a CR-at-EOL comparison. Maven `clean verify` passed against all three Paper APIs with JDK 26 and the repository-local cache, and the same production JAR passed existing probes on Paper 1.21.11-131, 26.1.2-53 and 26.3-227 with Java 26, including Geyser-Spigot and Floodgate form codec assertions on 26.3. A separate disposable startup check reproduced config overwrite after a YAML parse error, while the minimum-Java runtime matrix, live player controls and GitHub publication behavior remain unverified.

**Findings** · P0 0 · P1 8 · P2 8 · P3 4  
**Plan** · 8 PATCH tasks · 1 TEST task

## 2. Implementation Plan

Default model is **GPT6.2 Sol**.

| Order / task | Objective | Finding IDs | Requires / gates | Effort | Codex chat |
|---|---|---|---|---|---|
| 1 / PATCH-01 | Require current chest access | P1-01, P1-02 | — | High | New |
| 2 / PATCH-02 | Make config loading safe | P1-03, P2-01 | — | High | New |
| 3 / PATCH-03 | Reject unsafe recipe rules | P1-04, P2-02 | PATCH-02 | High | New |
| 4 / PATCH-04 | Use stack-aware packing | P1-05, P2-03, P3-01 | PATCH-03 | High | PATCH-03 |
| 5 / PATCH-05 | Protect player preferences | P1-06, P1-07, P2-04, P3-02 | PATCH-02 | High | New |
| 6 / PATCH-06 | Stabilize auto-pack and cooldown | P2-05, P2-06, P3-03 | PATCH-01, PATCH-05 | Medium | PATCH-01 |
| 7 / PATCH-07 | Bound main-thread block lookups | P2-07 | PATCH-06 | Medium | PATCH-01 |
| 8 / PATCH-08 | Verify the exact release candidate | P1-08, P2-08, P3-04 | — | High | New |
| 9 / TEST-01 | Verify integrated fixes | — | PATCH-04, PATCH-07, PATCH-08 | Medium | New |

Use the listed order in one checkout. If a continuation chat is unavailable, run its prompt in a fresh chat.

### PATCH-01 — Authorize chest packing against the open view

- **P1-01** — The chest command resolves a looked-at block directly to storage, so its permission check never establishes access to that chest.
- **P1-02** — Java chest packing can retain a chest inventory across scheduled passes after the player’s open view changes.

**Model:** GPT6.2 Sol — High

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. Inspect src/main/java/crosis47/minecraft/smartpack/commands/PackCommand.java, especially handleChestPackCommand (line 253 in the reviewed revision), onInventoryClick, getLookedAtChestInventory, isChestInventory, packOpenedBedrockChest, continuePackExecution and PackRequest. The command gets storage from a looked-at chest block. Java item activation defers target selection and the normal chest request retains the inventory across settle ticks. The Bedrock route already requires a successful open and finishes in the confirmed view's tick. src/main/resources/plugin.yml grants smartpack.use and smartpack.chest by default.

Make the native chest-open decision authoritative in command and item modes. Keep the command's line-of-sight targeting, permitted single and double chests, existing permissions and config switches. Use a cancellable, normal server open flow for the exact command target, or an equivalent server-supported authorization path that honors vanilla locks, obstruction and protection integrations. Do not synthesize an open confirmation or rely on a block inventory or location alone. For Java item activation bind the original real chest view and stop a chest action when that view changes. Validate the same player, current authorization and current target before mutation. Reuse the confirmed-view path for the form and fallback menu. Prefer finishing in the confirmed tick as Bedrock does. If any chest settling remains necessary, require the same authorized view on every pass. Keep player-inventory settling and chest-specific feedback.

Extend the existing SmartPackerProbe and CompatibilityProbe with defensive assertions for allowed single and double chests, denied or unconfirmed access, changed views, and permissions. Assert exact chest totals for allowed operations and byte-for-byte or stack-for-stack equality for denied operations. Check that Java cannot silently retarget from a stale chest action to the player inventory. Run the probe in a disposable Paper world. Update README.md and the chest_pack comments in config.yml if command packing now opens the chest on screen. Real protection-plugin and client checks are still required before release.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-02 — Preserve the last valid configuration

- **P1-03** — Paper 26.3 reproduced a startup YAML parse error followed by replacement of the administrator’s file with defaults.
- **P2-01** — The migration path rewrites current files on every reload and stamps newer config versions with an older schema number.

**Model:** GPT6.2 Sol — High

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. In src/main/java/crosis47/minecraft/smartpack/SmartPack.java inspect onEnable, reloadPluginConfig, updateConfigIfNeeded, updateCraftingTableContainerSettings and migrateBuiltInPackRecipes. Inspect the /pack reload handler in commands/PackCommand.java. Paper's JavaPlugin.reloadConfig uses YamlConfiguration.loadConfiguration, which logs parsing errors and returns a fallback configuration. SmartPack subsequently calls saveConfig and reports success. A disposable Paper 26.3 run logged the malformed YAML error, logged an upgrade from 0 to 22, and removed the original file marker. saveConfig also logs and absorbs I/O failures.

Stage a strict load and validate the candidate before applying it. Preserve the original file on parse, read or migration-write failure. At startup provide an actionable failure if no valid config is available. On reload retain the last valid runtime config, catalog and SmartPacker recipe and give the sender an accurate failure result. Generate defaults for a truly missing first-run file. Rewrite only when migration or missing-default materialization requires it and publish the migrated file safely only after the write succeeds. Handle a newer schema without rewriting or lowering its version, with a clear diagnostic and a documented policy for whether it can be used. Keep independently configured bundle and shulker settings, legacy combined-to-bundles behavior, comments and existing pack recipe migration semantics. Preserve supported config access used by current callers and probes.

Extend PackRecipeProbe and CompatibilityProbe using temp config files and existing startup/reload checks. Cover malformed file preservation and reload recovery, write failure where the environment can simulate it, current file unchanged on a no-op reload, newer version retained, v17 recipe overrides/comments and legacy container options. Verify first-run creation, a successful valid reload, and diagnostics on failures. Use the repository's disposable Paper probe.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-03 — Validate the effective recipe graph before packing

- **P1-04** — Custom rules can enter the packing loop without termination or arithmetic guarantees, leaving the server tick vulnerable to non-converging work or invalid output counts.
- **P2-02** — Custom reversibility checks repeatedly scan the registry and apply different matching rules from automatic discovery.

**Model:** GPT6.2 Sol — High

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. Verify config loading preserves the last valid state and writes only successful migrations. Inspect PackRecipeCatalog.load, collectConversions and reachesInput in src/main/java/crosis47/minecraft/smartpack/PackRecipeCatalog.java, SmartPack.reloadPackRecipes and validatePackRecipes through matchesSingleMaterialChoice, and PackCommand.pack, runPackPass and tryPack. Discovery checks whether a discovered rule closes a cycle. Custom edges can reach the packing loop with only advisory checks. runPackPass treats any successful conversion as progress, pack has an unbounded loop, and output multiplication currently uses int arithmetic.

Build one validated effective rule set per catalog refresh. Canonicalize input identity, diagnose duplicate aliases deterministically, validate both item types and positive quantities, and exclude effective rules with no progress or a cycle. Keep invalid override precedence explicit and documented. Use checked or widened arithmetic and inventory capacity bounds before allocating or mutating. Keep legitimate acyclic custom conversions, including intentional expanding overrides, and keep automatic discovery exact in both directions. Reuse a single registry scan and common ingredient extraction for discovery and custom validation. Make the reversibility warning and optional disable apply consistently to the conversion actually performed. Grouped material choices must recognize a recipe that truly accepts a plain item. Exact choices, metadata or remaining items that cannot round-trip must not be treated as proof of reversibility. Preserve any demonstrably supported custom variant behavior explicitly and document validation differences. Keep the existing public configuration/catalog entry points compatible or update their verified callers together. Emit diagnostics on catalog refresh instead of logging the same invalid rule during each pack.

Extend PackRecipeProbe for validation and graph invariants: accepted acyclic custom and discovered chains, rejected self-edges and cycles, ambiguous conversions, grouped choices, incompatible exact choices and metadata, and clean reloading of the catalog. Exercise invalid definitions through catalog validation and overflow through bounded calculation assertions. Preserve the existing custom-override fixture and confirm disabled rules cannot reach live inventory writes. Run the disposable Paper probe.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-04 — Preserve item data and report real packing capacity

- **P1-05** — Material-only removal can consume named or custom items, and material-only merging can put plain output into a customized stack.
- **P2-03** — A material-count estimate can disagree with a real capacity failure, suppressing the full-inventory explanation.
- **P3-01** — The per-attempt messaging branch is disabled at every caller, and two result fields are unread.

**Model:** GPT6.2 Sol — High

**Implementation Prompt — Continue in PATCH-03's Codex chat**

```text
Work in SmartPack. Verify the effective recipe catalog rejects invalid and cyclic rules and guards conversion arithmetic. In src/main/java/crosis47/minecraft/smartpack/commands/PackCommand.java inspect countContentsByMaterial, collectSkippedExcludedMaterialsForRun, tryPack (line 1817 in the reviewed revision), removeFromContents, addToContents, evaluateRemainingInventoryFailures and estimateAdditionalSlotsNeededForPackedState. Consumption and merging compare only Material. The failure check calls the committing helper, then uses type-only counts to decide whether feedback should be shown.

Use one stack-aware simulation and a separate verified commit. Plain material conversions must leave named, component-bearing and plugin-marked inputs intact. Merge into compatible stacks using actual stack and inventory limits. Use the same eligibility in preflight, counts and conversion summaries. Preserve all-or-nothing behavior for a conversion that does not fit and keep the check that the live inventory still matches the simulation source. Make feedback read-only and based on the actual blocked plan. Keep any nearby-pickup estimate bounded and clearly supplemental to the real capacity result. When an exact combined estimate is unavailable, preserve truthful blocked feedback. Preserve existing tiers, exclusions, messages and supported tokens, with corresponding config/documentation updates if estimate wording needs clarification.

Delete the unused sendInventoryFullMessages argument and dead feedback branch in tryPack, AttemptResult.leftoverInput and InventoryFailure.additionalSlotsNeeded after confirming their current uses. Retain the actual attempt capacity and fields consumed in feedback. Update CompatibilityProbe's reflective tryPack entry point if the signature changes and reuse its real-inventory cases. Add targeted assertions for mixed plain and customized stacks, destination metadata and stack limits, unchanged storage on insufficient capacity, and accurate feedback with display.list both enabled and disabled. Confirm a read-only capacity check cannot mutate storage, and verify existing tiered totals and remaining counts on disposable Paper.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-05 — Keep exclusion edits and saved preferences consistent

- **P1-06** — Write failures are logged asynchronously, while reload clears the live preferences before it knows whether SQLite can load them.
- **P1-07** — Exclusion drafts change live packing rules before Apply or Close, making Cancel unable to undo conversions that already ran.
- **P2-04** — An open exclusion page resolves clicks against the newest catalog order, so reload can change which item a displayed slot edits.
- **P3-02** — The row-at-a-time exclusion setter and its delete helper have no callers in the checkout.

**Model:** GPT6.2 Sol — High

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. Verify failed config reloads preserve live state and report failure. Inspect src/main/java/crosis47/minecraft/smartpack/SmartPack.java's preference and exclusion methods, storage/PlayerExclusionStore.java, and commands/PackCommand.java's excludeMenuSessions, handleExcludeMenuClick, onInventoryClose, applyExcludeMenuChanges and cleanupPackExecution. SQLite executor tasks catch and log write failures, so flushPendingWrites only proves queue order. Reload clears each cache before reading. ExcludeMenuSession keeps only the starting snapshot while clicks change live state. Click dispatch recomputes the sort order instead of using the rendered slot mapping.

Stage menu edits until Apply or Close, and discard them on Cancel. Store the displayed slot-to-material mapping with the owning view, or invalidate and refresh a stale view before any edit. Preserve Java and Bedrock click rules, pagination, feedback and one commit per view, including replacement and disconnect. Merge the actual draft changes against current state so a next-run exclusion consumed while editing is not restored by Cancel or an unrelated edit. Capture and consume next-run exclusions for the accepted pack run so later edits survive cleanup. Retain Java/Bukkit main-thread ownership of live player state.

Keep one serialized SQLite writer and the existing database/schema. Make write outcome observable and avoid reporting an unsaved change as durable. Preserve the last usable state and pending work on read or write failure, with an explicit recovery/retry policy that prevents older results from replacing newer edits. Do not wait without a bound on the server thread during config reload; use the existing cache as authoritative between successful commits. Keep the SQL replacement transaction and make resource ownership safe when PRAGMA setup, commit or shutdown fails. Remove PlayerExclusionStore.setPersistentExclusion and its private deletePersistentExclusion helper after checking the repository's callers and supported integration surface. Keep the replacement path.

Reuse ExclusionMenuProbe and CompatibilityProbe. Adjust draft assertions to distinguish visible draft from live exclusions, retaining Apply, Cancel, Close and pagination coverage. Add a harmless pack while editing, reload while a page is open, rapid successive edits and an in-flight next-run change. In a disposable database validate normal reload/restart, failure retained and reported, then recovery to the latest intended settings. Keep normal preference and exclusion data readable with no schema migration.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-06 — Make scheduled activation session-safe

- **P2-05** — Delayed auto-pack can survive reconnect, and a busy run can discard a queued trigger after charging its throttle.
- **P2-06** — Disconnect clears the per-player SmartPacker cooldown, making its duration depend on connection state.
- **P3-03** — The once-per-second tooltip refresh rewrites unchanged SmartPackers and can resend the full inventory.

**Model:** GPT6.2 Sol — Medium

**Implementation Prompt — Continue in PATCH-01's Codex chat**

```text
Work in SmartPack. Verify authorized chest operations use the confirmed current view and preferences keep their last usable state during database errors. Inspect src/main/java/crosis47/minecraft/smartpack/commands/PackCommand.java's queueAutoPack, executePack, continuePackExecution, onPlayerQuit, tryStartSmartPackerCooldown, refreshSmartPackerCooldownTooltips and refreshSmartPackerItems. queueAutoPack uses a UUID membership flag and resolves a possibly new Player later. Quit removes the flag but leaves the scheduled callback and clears the per-player item cooldown. Auto-pack records its last run just before an execution that can reject the request as busy. SmartPack.updateSmartPackerItemLore always reports an update after recreating the same metadata.

Bind queued and running work to the original session. Clean up only its own queued or running state. Recheck the trigger and existing permissions, activation and preference at execution. Advance the cooldown only for an accepted automatic attempt. If an active pack already covers arriving materials, coalesce the trigger. Otherwise preserve a bounded follow-up for a still-valid trigger when the current run finishes. Keep pickup delays and preference semantics, and avoid recurring idle retries. Keep the configured per-player item cooldown across reconnects in the same server process until it expires. Preserve bypass, ready notice and Java and Bedrock tooltip behavior. Skip unchanged cursor and inventory writes, and call the full refresh only when required for changed stacks.

Extend CompatibilityProbe or SmartPackerProbe to check reconnect with queued work, preference/trigger changes between queue and run, a qualifying pickup when busy, no duplicate follow-up, item cooldown timing across reconnect and unchanged versus actual tooltip updates. Use the existing server scheduler and probe harness. Leave restart-persistent cooldowns outside this patch.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-07 — Bound nearby crafting-table searches

- **P2-07** — Nearby checks do cubic work for an uncapped radius and can repeat on movement and during settling, with no unloaded-chunk check.

**Model:** GPT6.2 Sol — Medium

**Implementation Prompt — Continue in PATCH-01's Codex chat**

```text
Work in SmartPack. Verify automatic trigger coalescing and the existing crafting-table eligibility rules before editing. In src/main/java/crosis47/minecraft/smartpack/commands/PackCommand.java inspect onPlayerMove, getCraftingRequirementState, playPackNoiseIfAwayFromCraftingTable, getCraftingTableRange and both isNearCraftingTable overloads. The work is cubic in the configured radius in the worst case, can run twice on each qualifying block crossing, and can repeat during settle ticks. There is no configured maximum, world-height clipping or loaded-chunk guard. The source establishes work scaling. Real tick-time impact has not been measured.

Bound and document an evidence-based supported range while preserving the current default of 5, sphere/block-position semantics and current-world checks. Skip out-of-height coordinates and avoid forcing chunk loads for a nearby requirement. Keep the command noise and auto-entry boundaries consistent with the eligibility check. Reuse same-state lookups only where they reduce measured work and cannot hide table placement, removal or boundary transitions. Preserve independent bundle and shulker handling and the existing requirement modes. Update requirements.crafting_table_range in src/main/resources/config.yml and README.md if range or loaded-area behavior changes.

Use the existing disposable Paper probe or instrumentation to record worst-case block lookups and, when stable enough, tick cost before and after on representative loaded and chunk-edge cases. Test exact sphere boundaries, height and chunk edges, default and out-of-range config, table removal and placement, nearby-auto entry and command noise. No sustained scanning benchmark infrastructure is needed.

Use `powershell -NoProfile -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify` on Windows and keep the Maven cache at `.mvn/repository`.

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

### PATCH-08 — Gate stable publishing on the built artifact

- **P1-08** — The stable workflow can publish a JAR after Maven packaging even when the separate runtime compatibility workflow fails.
- **P2-08** — Runtime CI packages only SmartPack and the probe, so the provider-specific codec assertions silently skip.
- **P3-04** — Release workflows restore setup-java’s home-directory Maven cache while Maven resolves from the checkout-local cache.

**Model:** GPT6.2 Sol — High

**Implementation Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. Inspect .github/workflows/release.yml, dev-release.yml, compatibility.yml, .mvn/maven.config and src/test/java/crosis47/minecraft/smartpack/compatibility/CompatibilityProbe.java. Stable publication currently proceeds after clean package. The independent Paper workflow neither gates the resolved release SHA nor establishes that its tested file is the uploaded one. CompatibilityProbe.checkBedrockForms skips absent providers and CI supplies none. actions/setup-java v5's Maven cache path is ~/.m2/repository. This repository requires .mvn/repository.

Reuse the existing Paper compile/runtime checks in the stable release path. Resolve the candidate SHA for the version bump, tag and manual paths before verification. Build the production JAR once for that candidate, use that exact artifact for the supported runtime matrix and require the corresponding probe result before tag creation or asset publication. Keep the probe separate from the production asset. Keep branch and tag entry points, version checks, release notes and intended recovery paths, and ensure reruns validate the resolved SHA and JAR again before modifying assets. Restrict writes to publication steps or their separate job as practical. Preserve independently running development prereleases.

For one controlled 26.3 check, reuse the existing provider codec assertions with known compatible, pinned Geyser-Spigot and Floodgate fixtures on loopback in a disposable world. The provider-enabled run must fail if either configured provider or its assertions are missing. Plain Paper jobs should explicitly report the provider coverage skip. Keep this within the existing harness and keep a real client check separate. Replace or remove the ineffective setup-java Maven cache. Any replacement must cache .mvn/repository and use keys specific to the dependency inputs. Do not use target as a Maven cache.

Validate YAML and shell syntax and the workflow dependency graph. In a no-publish run or equivalent dry run, verify matching candidate SHA and JAR checksum, expected Java versions and provider results, and failure behavior when compatibility does not pass or evidence does not match the candidate. Check that manual existing-tag and version-bump resolution still work. Do not create or mutate release tags or assets during validation. Update README.md's compatibility and release instructions.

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

### TEST-01 — Run the integrated release-candidate regression checks

Verify chest authorization, config and data recovery, stack-safe packing, player activity and the release gate together.

**Model:** GPT6.2 Sol — Medium

**Testing Prompt — Start a fresh Codex chat**

```text
Work in SmartPack. This task is validation only. Confirm the checkout includes authorized chest targets on each supported activation route, preserving config reload and failed migrations, a validated recipe catalog and stack-aware commits, staged exclusions and recoverable storage, session-safe automatic activation, bounded nearby checks, and a stable workflow that gates the exact artifact. If any of these behaviors or their focused checks are absent, report the missing prerequisite before treating the candidate as validated.

Use the existing Maven and CompatibilityProbe workflows. Compile against Paper API 1.21.11-R0.1-SNAPSHOT, 26.1.2.build.53-stable and 26.3.build.222-stable with JDK 25 or a supported newer build JDK. Run the same 26.3-built JAR on disposable Paper 1.21.11 with Java 21, and 26.1.2 and 26.3 with Java 25. Record Paper builds, Java versions, artifact checksum, explicit skips, and PASS/FAIL markers. Require the controlled 26.3 provider-enabled check to execute its Geyser-Spigot and Floodgate assertions. Never use target as a Maven cache. The repository-local cache is .mvn/repository.

Check the expanded probe results for confirmed chest ownership and exact inventory totals, metadata preservation, correct capacity feedback, migration/file preservation, SQLite failure and recovery, temporary and permanent exclusions across menu actions and packing, reconnect/cooldown behavior and crafting-table boundary triggers. Check that no compatibility failure can reach the stable publication step. Use synthetic player IDs, items, configs and databases in disposable worlds. Report new defects without modifying production code. The release candidate also requires GATE-01, a real Java and Bedrock client check on isolated Paper. This automated task cannot mark that gate passed. Do not publish or deploy.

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

## 3. Outstanding Reviewer Actions & Risks

- **GATE-01 · Release blocker.** After TEST-01 passes, use its exact JAR on isolated Paper with the supported Java runtimes and connect one Java client and one Bedrock client through Geyser. Use disposable players, inventories and an installed protection integration. Confirm allowed chest packing on a single and double chest, denied opens leaving storage untouched, and closing or switching chest views leaving the old target untouched by later ticks. Check the Bedrock form and fallback menu, Java’s inventory gesture, Apply and Cancel, one successful auto-pack pickup and visible cooldown readiness. Stop the release on unexpected inventory changes, a failed access check, or any control that fails to complete. [Paper inventory-open behavior](https://jd.papermc.io/paper/1.21.11/org/bukkit/event/inventory/InventoryOpenEvent.html)
- **Baseline coverage.** The probe suite uses server-side fixtures and simulated inventory events. The local runs used cached Paper server builds and Java 26. Stable publication needs the Java 21/25 and provider evidence in TEST-01 plus the client check above. PATCH-07 includes measurement because there is no representative production tick profile.
