<p align="center">
  <img src="docs/branding/smartpack-hero.png" alt="SmartPack branding banner" width="900">
</p>

<h1 align="center">SmartPack</h1>

<p align="center">
  <strong>Pack more. Carry less. Play smarter.</strong>
  <br>
  A Paper plugin for fast, safe Minecraft inventory compression with <code>/pack</code>.
</p>

<p align="center">
  <img src="docs/branding/smartpack-features.png" alt="SmartPack feature summary" width="900">
</p>

SmartPack packs inventory materials into compact storage forms, such as nuggets to ingots, ingots to blocks, and redstone to redstone blocks. It discovers reversible compression recipes from the server and supports custom conversions in `config.yml`.

## Highlights

- Safe inventory simulation before item changes are applied.
- Command, Smart Packer item, and optional auto-pack activation.
- Optional Smart Packer cooldown mode with live tooltip updates and a ready ActionBar notice.
- Chest inventory packing through `/pack chest` or the Smart Packer item.
- Per-player material exclusions through `/pack exclude`.
- Bedrock SmartPacker actions and exclusion controls for servers using Geyser.
- Configurable crafting-table requirements.
- Automatic discovery of reversible compression recipes, with optional validation for custom recipes.
- Inventory-full feedback with extra-slot estimates.

### Optional BlockNexus integration

With compatible builds of both plugins installed, SmartPack offers newly packed blocks to your Nexus after manual or automatic inventory packing finishes. Carry a Nexus and bind the output block as you would for automatic pickups. Unmatched blocks and overflow stay in inventory. Packing a chest leaves all results in the chest.

## Requirements

- Target compatibility: Paper 1.21.11 through 26.3 (one plugin JAR)
- Java 21+ for Paper 1.21.11; Java 25+ for Paper 26.x
- JDK 25+ and Maven 3.x when building from source

The build targets the Paper 26.3 API and emits Java 21 bytecode. The
`api-version` in `plugin.yml` deliberately stays at `1.21.11`: it declares the
minimum server API, not the newest supported server. SmartPack uses public
Bukkit/Paper APIs and does not depend on Minecraft internals or remapping.
Versions below 1.21.11 are not supported.

## Install

1. Download the SmartPack JAR from [GitHub Releases](https://github.com/Crosis47/SmartPack/releases) and put it in your Paper server's `plugins/` directory.
2. Start the server once to generate `plugins/SmartPack/config.yml`.
3. Run `/pack` to pack inventory materials, or `/pack exclude` to choose materials to skip. If `/pack` asks for a crafting table, stand near one and try again.
4. After changing the config, run `/pack reload` with `smartpack.reload` permission.

SmartPack keeps the previous settings and recipes if `/pack reload` fails.
Check the server log for the file path and the cause. If the file cannot be
loaded at startup, SmartPack disables itself until you fix or restore it and
restart the server. A config from a newer SmartPack release is left untouched
and requires a compatible SmartPack release or a config backup from this version.
Set `activation.mode` to `COMMAND` or `SMART_PACKER_ITEM` and set
`requirements.crafting_table_mode` to `DISABLED`, `INVENTORY_ONLY`, `NEARBY_ONLY`,
or `INVENTORY_OR_NEARBY`. Leaving either key out uses the bundled default. An
invalid mode prevents SmartPack from applying the edited file.
When `SMART_PACKER_ITEM` mode is enabled, its crafting recipe must be valid for
the configuration to load.

### Upgrading a linked config file

SmartPack can load a current, complete `config.yml` through a symbolic link to a
regular file. If it needs to upgrade the file or save missing defaults, it
refuses to replace the symbolic link. It also refuses to replace a hard-linked
file when Java's filesystem provider exposes its link count.

The default Java filesystem provider on Windows does not expose NTFS hard-link
counts. The same limitation applies to other providers without `unix:nlink`.
On those providers, upgrading a hard-linked `config.yml` can leave its other
names pointing to the old contents. Before upgrading a linked config, stop
Paper, copy the contents to a separate backup, remove only the SmartPack
`config.yml` link, and copy the backup to `plugins/SmartPack/config.yml` as a
regular file. Start Paper with the upgraded JAR and use that standalone file
for future edits. Keep the backup until you have checked the settings.

### Bedrock setup

SmartPack detects Bedrock sessions through Geyser-Spigot or Floodgate on the
Paper server, including linked accounts. If Geyser runs on a proxy, install
Floodgate on the Paper backend and configure
[Floodgate data forwarding](https://geysermc.org/wiki/floodgate/api/#using-the-api-on-backend-servers).

## Commands

| Command | What it does | Permission |
| --- | --- | --- |
| `/pack` | Pack eligible inventory materials | `smartpack.use` |
| `/pack chest` | Pack the chest you are looking at in command mode | `smartpack.chest` |
| `/pack exclude` | Choose materials to skip | `smartpack.use` |
| `/pack auto` | Toggle automatic packing in command mode | `smartpack.auto` |
| `/pack reload` | Reload the config | `smartpack.reload` |

All `/pack` subcommands require `smartpack.use`. Type `/pack` followed by a
space to see the subcommands available to you. On Bedrock, command suggestions
must be enabled in Geyser.

For `INVENTORY_ONLY` and `INVENTORY_OR_NEARBY`, use
`requirements.crafting_table_check_bundles` and
`requirements.crafting_table_check_shulker_boxes` in `config.yml` to count
crafting tables inside carried containers. Both settings default to `false`.
A table inside a bundle inside a shulker box requires both settings. An enabled
legacy `requirements.crafting_table_check_containers` setting carries over to
bundles. Run `/pack reload` to apply config changes.

`/pack chest` opens the single or double chest you are looking at within reach and
packs it while the chest is open. The server must allow you to open the chest.

To make remote packing audible, set `activation.noise_without_crafting_table`
to `true` in `config.yml` and run `/pack reload`. A successful `/pack` or
`/pack chest` plays a smithing table sound at the player and emits a vibration that
nearby sculk sensors can detect. A placed crafting table within
`requirements.crafting_table_range` keeps the command quiet. The same range
applies to nearby requirements and nearby auto-pack. It defaults to 5 blocks and
is clamped to 0–8. The search uses an inclusive sphere around the player's block
position and checks only loaded chunks in the player's world. At 0, only that
block position is checked.
Recipes that qualify for `requirements.bypass_crafting_table_for_small_recipes`
are also quiet. A run that also packs a recipe above the bypass limit can still
make noise.

### Packing recipes

At startup and on `/pack reload`, SmartPack looks for loaded, single-material
crafting recipes that reduce item count and have a matching unpacking recipe
with the exact reverse quantities. This includes eligible datapack recipes.
The packing command runs the compression direction. Unpacking uses the
server's crafting recipe.

SmartPack packs plain items and keeps named, customized, and plugin-marked
stacks intact. It packs all complete batches for an input together when their
output fits. If several conversions are blocked, the slot message reports
how much space will unblock at least one of them. Manual inventory packing can show a separate
estimate for nearby drops using `inventory_full.include_nearby_pickups`.

Use `pack:` in `config.yml` to add custom conversions or select a conversion
for an input with multiple matches. Each item type can have one entry. For
example, `IRON_INGOT` and `minecraft:iron_ingot` identify the same input, so
configuring both rejects both entries. Any configured input reserves that
item type, even if its rule is invalid or disabled. Remove the entry to
restore automatic discovery for that input.

Custom rules may increase item count if their output fits in the inventory.
Both quantities must be positive whole numbers and the input and output must
be different items. SmartPack rejects every custom rule in a custom cycle.
When a discovered rule would close a cycle with custom rules, the valid custom
rules take precedence.

Discovery requires material choices that all accept the same plain item and
an exact plain-item round trip. Custom validation also accepts exact ingredient
choices that match a plain stack. A recipe that needs or produces customized
items or leaves crafting remainders cannot establish a round trip. Custom rules
without a round trip can be warned about and disabled using the `validation:`
settings. A custom rule with a matching plain forward recipe may still run
under the disable option for these output families: wool, carpet, beds, banners,
concrete and concrete powder, stained glass and panes, colored terracotta,
colored shulker boxes, colored candles, and dyes. This exception applies only
to explicit custom rules and can still trigger a warning about the missing
round trip.

On upgrade, SmartPack removes old bundled entries with their original values and
keeps customized entries. Run `/pack reload` after changing loaded recipes or
editing `pack:`.

### SmartPacker on Java and Bedrock

With `activation.mode: SMART_PACKER_ITEM`, Java players right-click the
SmartPacker in their inventory to pack, or shift-right-click to toggle auto mode.
Right-clicking it while a chest is open packs that chest.

Detected Bedrock players hold the SmartPacker and use it on a block to open its
action form. Select **Pack Inventory**, **Pack Chest**, or **Enable Auto** /
**Disable Auto**. After selecting **Pack Chest**, use the held SmartPacker on a
chest within 15 seconds. SmartPack packs the chest only if it opens for you.
If the server cannot send a form, the chest-style menu provides the same actions.

The Bedrock form and the item lore show whether auto mode is enabled for your
account. The form only offers the action if you have `smartpack.auto` and the
server allows auto-pack. In cooldown mode, the item shows the cooldown in place
of auto-mode instructions.

### Exclusions on Java and Bedrock

Open `/pack exclude`. Java players left-click materials for next-run skips and
right-click for permanent exclusions. Their menu has no mode button.

On Bedrock, use **Edit Mode** in the bottom row to switch between **Next Run
Only** and **Permanent**, then click or tap the materials you want to change.
The menu opens in Next Run Only mode. Your selected mode stays active as you
change pages.

Permanent exclusions survive server restarts. **Apply Changes** or closing the
menu keeps edits; **Cancel Changes** restores the settings from when it opened.
Item-change messages appear when edits are applied, reporting only the final
changes. Editing the menu is silent, and canceled edits are not announced.

## Documentation

The full setup and usage guide lives in the GitHub Wiki:

- [SmartPack Wiki](https://github.com/Crosis47/SmartPack/wiki)
- [Installation](https://github.com/Crosis47/SmartPack/wiki/Installation)
- [Commands and Permissions](https://github.com/Crosis47/SmartPack/wiki/Commands-and-Permissions)
- [Configuration](https://github.com/Crosis47/SmartPack/wiki/Configuration)
- [Chest Packing](https://github.com/Crosis47/SmartPack/wiki/Chest-Packing)
- [Recipe Configuration](https://github.com/Crosis47/SmartPack/wiki/Recipe-Configuration)
- [Troubleshooting](https://github.com/Crosis47/SmartPack/wiki/Troubleshooting)

## Build

```bash
mvn clean package
```

The compiled jar is created in `target/` as `smartpack-<version>.jar`.

In Windows Codex sessions that provide a managed HTTP proxy, use:

```powershell
powershell -File .mvn/Invoke-Maven.ps1 -B -ntp clean verify
```

Maven does not automatically use the session's `HTTPS_PROXY` environment
variable. The helper reads the current proxy address and creates temporary
Maven settings, preserving any default user settings and removing the temporary
copy afterward. Outside a proxy environment it runs Maven normally. It does not
change global Codex settings or the repository-local dependency cache.

Maven uses the repository-local cache in `.mvn/repository`, configured by
`.mvn/maven.config`. GitHub Actions uses the same repository path. Compatibility
CI also compiles against Paper 1.21.11 and 26.1.2 to catch accidental use of
newer APIs:

```bash
mvn clean verify -Dpaper.api.version=1.21.11-R0.1-SNAPSHOT
mvn clean verify -Dpaper.api.version=26.1.2.build.53-stable
```

The Paper Compatibility workflow runs the same production JAR on Paper 1.21.11
with Java 21, and Paper 26.1.2 and 26.3 with Java 25. Each disposable
server checks plugin startup, command registration/reload, SQLite exclusions and
auto-pack preferences, tiered chest inventory packing, full-inventory safety,
Smart Packer item metadata, recipe registration, and cooldown tooltip updates.
The probe also checks command visibility, exclusion editing, pagination, Apply
and Cancel, the SmartPacker's auto-mode controls, chest open vetoes, and changed
chest views. Plain Paper jobs report Bedrock provider coverage as skipped. A
separate loopback-only Paper 26.3 run requires the pinned Geyser-Spigot and
Floodgate fixtures and verifies that both encode the SmartPacker form and handle
button selections and dismissal. The server probe in `src/test/` is packaged
separately from the production JAR. Console logs and results are retained as
workflow artifacts.

Before releasing, also check player-driven `/pack`, `/pack chest`, the exclusion
menu, auto-pack triggers, Smart Packer crafting, and cooldown interactions in
game. Use the server's protection plugins to verify that allowed chests open and
pack, and that denied chests stay unchanged. Use separate test worlds for each
version. Use a real Bedrock client connected through Geyser to check menu
rendering, autocomplete and chest access.

## Release

GitHub Actions publishes a release when a version bump in `pom.xml` reaches
`master`. Include the `pom.xml` change and matching `CHANGELOG.md` entry in the
release PR.

The workflow resolves the release commit first and verifies that the tag
matches that commit's Maven version. It builds the production JAR once with
Java 25 and requires every compatibility job to pass with that commit and the
same JAR checksum. Only then can it create `v<version>` or publish or replace
the GitHub release asset. Release notes come from the matching `CHANGELOG.md`
entry at the release commit.

Releases can still be created by pushing a version tag directly:

```bash
git tag v2.2.0
git push origin v2.2.0
```

The workflow can also be run manually from the Actions tab with either `X.Y.Z`
or `vX.Y.Z`. Manual runs verify the commit at an existing matching tag. For a
new tag they verify the selected ref's commit and create the tag after checks
pass. To retry a failed release, choose **Re-run all jobs** so the build and
compatibility results come from the same attempt. To recover publication for an
existing tag, manually run **Release** with that tag. The tagged commit must
contain the compatibility probe and pass the current checks before assets can
be replaced. To test a commit without publishing, dispatch **Paper
Compatibility** on its branch or tag.

### Development Releases

Development branch pushes publish GitHub prereleases through the Dev Release
workflow. It runs on pushes to any branch except `master` or `main`.

Each build creates a historical prerelease tag named
`smartpack-dev-<branch>-<timestamp>` and uploads a jar named
`SmartPack-dev-<branch>-<timestamp>.jar`, using a UTC timestamp such as
`20260505-223000Z` at the end. A new push creates a new prerelease instead of
replacing older builds. These builds are for testing and do not replace the
stable `master` version-bump release flow.

## License

SmartPack is licensed under the GNU General Public License v3.0. See [License.md](License.md).

## Credits

SmartPack is a fork of the original [MinecraftCondensePlugin](https://github.com/rd156/MinecraftCondensePlugin) by `rd156`.
