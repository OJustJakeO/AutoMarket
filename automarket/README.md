# AutoMarket 0.2.1 (Paper 26.3)

AutoMarket is a Vault-backed, automatic player sell market with a spawn selling chest and static supply-trader villagers.

## Commands
- `/automarket` - open the selling GUI
- `/automarket givechest` - admin-only special Spawn Sell chest
- `/automarket price <material>` - current unit price
- `/automarket market` - brief market status
- `/automarket reload` - reload saved market data
- `/automarket history` - show your 10 most recent recorded sales
- `/automarket set <material> <multiplier>` - admin sets a material's global price multiplier (clamped to configured bounds)
- `/automarket freeze` - admin toggles market price movement on/off
- `/automarket villager <lumber|miner|farmer|blacksmith|fisherman>` - admin spawns a static supply trader at their location
- `/automarket villager remove` - admin removes the nearest AutoMarket supply trader within five blocks
- `/automarket reset` - reset global market multipliers

## Permissions
- `automarket.use` (default true)
- `automarket.admin` (default op)

## Features
- Special chest item identified by PersistentDataContainer; ordinary chests cannot become the shop.
- One active market chest; admin can break and relocate it.
- Floating ArmorStand label above the chest; recreated on enable/place and removed on break.
- GUI has 45 item slots, a payout preview, sell and cancel buttons.
- Static supply traders offer basic materials through a separate purchase GUI; stock is curated by trader type.
- NPC purchases use the same Vault economy as AutoMarket sales.
- Buying prices are per-player and per-material; repeated purchases raise that player's price, which cools toward normal after inactivity (up to a one-hour reset).
- NPC buy prices are kept above the current AutoMarket sell price to reduce buy-and-resell arbitrage.
- Player buying profiles persist in `npc-buying-profiles.yml`.
- Shulker boxes and bundles can be sold by contents; the container is returned and unsellable contents are preserved.
- Discord webhook alerts for significant price upgrades/downgrades and important errors; individual sales are not broadcast.
- ChestShop prices are cached by material and its loaded-chunk index is built in small tick batches.
- Price snapshot per transaction; deposit is attempted before clearing sell inventory.
- Material-based estimated base values with global supply pressure and bounded price multipliers.
- Prices recover toward baseline every five minutes while below baseline.
- Items with custom names, lore, enchantments, or plugin PDC are rejected unless they match a configured PhoenixCrates reward fingerprint. Containers are processed by their contents.
- Market multipliers persist in `plugins/AutoMarket/market.yml`; the market chest location and Discord settings remain in `plugins/AutoMarket/config.yml`.
- Market data saves are coalesced for two seconds after price changes to avoid repeated disk writes during bursts.
- Player transaction history is appended asynchronously to `transaction-history.log` and `/automarket history` shows the player's latest 10 sales.
- Admins can set a material multiplier and freeze/resume price movement; `market.min-multiplier` and `market.max-multiplier` in `config.yml` define the allowed multiplier range.

## Build
Requires Java 25 and Gradle 8.14+ (or a compatible Gradle release). Run `gradle build`; output is `build/libs/AutoMarket-0.2.1-build<buildNumber>.jar`. GitHub Actions publishes the JAR directly as a release asset.
GitHub Actions compiles the plugin using Java 25. CI confirms compilation, but it does not profile a live server or replace testing on a backup server.

## Pricing caveat
Automatic base prices are heuristics, not an economic oracle. Plugin-added items are not automatically valued unless Bukkit registers them as Materials. Start with low balances and test sale limits on a staging server.
