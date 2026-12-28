# AutoMarket 0.2.1 (Paper 26.4.1)

AutoMarket is a Vault-backed, automatic player sell market with a spawn selling chest and static supply-trader villagers.

## Commands
- `/automarket` - open the selling GUI
- `/automarket givechest` - admin-only special Spawn Sell chest
- `/automarket price <material>` - baseline, multiplier, ChestShop observations and final unit price
- `/automarket market` - brief market status
- `/automarket reload` - reload saved market data
- `/automarket history` - show your 10 most recent recorded sales
- `/automarket set <material> <multiplier>` - admin sets a material's global price multiplier (clamped to configured bounds)
- `/automarket freeze` - admin toggles market price movement on/off
- `/automarket sellchest` (alias: `givechest`) - admin receives the AutoMarket selling chest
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
- Static supply traders offer up to 18 curated items per trader type through a separate purchase GUI: lumber (logs, saplings and fuel), miner (stone, ores and mining materials), farmer (crops, seeds and produce), blacksmith (metals, tools and armour), and fisherman (fish, fishing gear and aquatic supplies).
- AutoMarket traders use a tagged custom spawn exception so they can be placed in WorldGuard-protected spawn regions while natural and unrelated mob spawns remain subject to region flags.
- NPC purchases use the same Vault economy as AutoMarket sales.
- NPC base prices are separately configured under `npc-shop.prices.<MATERIAL>`; these fixed prices do not track global AutoMarket sell multipliers. If an item has no configured NPC price, the fallback is current sell price times `npc-shop.base-price-multiplier`.
- `npc-shop.minimum-sell-margin` keeps each NPC purchase price at least that multiplier above the current AutoMarket sell price (default 1.15) to discourage instant resale.
- Buying prices are per-player and per-material; repeated purchases raise that player's price, which cools toward normal after inactivity (up to a one-hour reset).
- NPC buy prices are kept above the current AutoMarket sell price to reduce buy-and-resell arbitrage.
- Player buying profiles persist in `npc-buying-profiles.yml`.
- Shulker boxes and bundles can be sold by contents; the container is returned and unsellable contents are preserved.
- Discord webhook alerts for significant price upgrades/downgrades and important errors; individual sales are not broadcast.
- ChestShop prices are cached by material and its loaded-chunk index is built in small tick batches. Its median buy price is only used after at least three shops are observed, and its influence is clamped between 0.5x and 2.5x.
- Price snapshot per transaction; deposit is attempted before clearing sell inventory.
- Rarity- and effort-based estimated baseline values for ordinary vanilla items, with explicit material classifications and separate Netherite scrap, ingot, block, template and equipment values.
- Global supply pressure and bounded price multipliers apply to ordinary material sales; prices recover toward baseline every five minutes while below baseline.
- Progressive bulk pricing is calculated across the total quantity of each material in a transaction: first 64 at 100%, next 192 at 85%, next 256 at 70%, and remaining units at 55%. Splitting stacks or using containers does not bypass the tiers. PhoenixCrates-priced rewards remain on their separate rarity price.
- PhoenixCrates reward fingerprints retain their independent drop-chance pricing, including the existing £1,000,000 ceiling. Exact configured custom reward items can be sold at their crate rarity price even when their underlying material is excluded from ordinary trading.
- Items with custom names, lore, enchantments, or plugin PDC are rejected unless they match a configured PhoenixCrates reward fingerprint. Containers are processed by their contents.
- Market multipliers persist in `plugins/AutoMarket/market.yml`; the market chest location and Discord settings remain in `plugins/AutoMarket/config.yml`.
- Market data saves are coalesced for two seconds after price changes to avoid repeated disk writes during bursts.
- Player transaction history is appended asynchronously to `transaction-history.log` and `/automarket history` shows the player's latest 10 sales.
- Admins can set a material multiplier and freeze/resume price movement; `market.min-multiplier` and `market.max-multiplier` in `config.yml` define the allowed multiplier range.

Command tab-completion is registered for AutoMarket subcommands, trader types, materials, and the webhook test action. Admin-only suggestions are hidden from players without `automarket.admin`.

## NPC shop configuration

The default config seeds prices for the initial trader stock. Edit `plugins/AutoMarket/config.yml` under `npc-shop.prices` to tune the spawn economy. Prices are per item and use your Vault economy's currency. The personal price multiplier is capped at 4x and linearly cools to baseline over one hour since that player's last purchase of that material. Buying one material never changes another material's personal profile.

## Build
Requires Java 25 and Gradle 8.14+ (or a compatible Gradle release). Run `gradle build`; output is `build/libs/AutoMarket-0.2.1-build<buildNumber>.jar`. GitHub Actions publishes the JAR directly as a release asset.
GitHub Actions compiles the plugin using Java 25. CI confirms compilation, but it does not profile a live server or replace testing on a backup server.

## Stable releases
Use **Actions → Stable AutoMarket Release → Run workflow** on the default branch and enter a numeric version (for example `0.2.2`). The workflow publishes a direct JAR asset as a stable GitHub Release. Automated builds remain prereleases.

## Pricing caveat
Automatic base prices are estimates and should be play-tested on a staging server. PhoenixCrates can be matched exactly when a reward has distinguishing metadata. A plain vanilla reward (for example, an unmodified diamond) is indistinguishable from the same item obtained normally; assigning that material the crate rarity price would also make every ordinary item of that material sell at that price. To price vanilla crate rewards independently, PhoenixCrates must tag those reward stacks with a unique persistent item marker that AutoMarket can recognise.
