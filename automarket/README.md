# AutoMarket 0.2.0 (Paper 26.3)

AutoMarket is a Vault-backed, automatic player sell market with a single admin-placeable spawn chest.

## Commands
- `/automarket` - open the selling GUI
- `/automarket givechest` - admin-only special Spawn Sell chest
- `/automarket price <material>` - current unit price
- `/automarket market` - brief market status
- `/automarket reload` - reload saved market data
- `/automarket reset` - reset global market multipliers

## Permissions
- `automarket.use` (default true)
- `automarket.admin` (default op)

## Features
- Special chest item identified by PersistentDataContainer; ordinary chests cannot become the shop.
- One active market chest; admin can break and relocate it.
- Floating ArmorStand label above the chest; recreated on enable/place and removed on break.
- GUI has 45 item slots, a payout preview, sell and cancel buttons.
- Price snapshot per transaction; deposit is attempted before clearing sell inventory.
- Material-based estimated base values with global supply pressure and bounded price multipliers.
- Prices recover toward baseline every five minutes while below baseline.
- Shulker boxes/bundles and items with custom names, lore, enchantments, or plugin PDC are not accepted.
- Market multipliers and chest coordinates persist in `plugins/AutoMarket/config.yml`.

## Build
Requires Java 25 and Gradle 8.14+ (or a compatible Gradle release). Run `gradle build`; output is `build/libs/AutoMarket-0.2.0.jar`.
The GitHub Actions workflow builds using Java 25. This source has not been compiled or server-tested in this workspace; test on a backup server first.

## Pricing caveat
Automatic base prices are heuristics, not an economic oracle. Plugin-added items are not automatically valued unless Bukkit registers them as Materials. Start with low balances and test sale limits on a staging server.
