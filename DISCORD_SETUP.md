# AutoMarket Discord Bot Setup

The Discord bot is optional and runs inside the AutoMarket Paper plugin. It uses the JDA library bundled into the AutoMarket JAR; no separate bot host is required.

## 1. Create the Discord application

1. Open https://discord.com/developers/applications and create a new application.
2. Open the **Bot** page and create a bot user.
3. Copy the bot token. Treat it like a password: do not share it, post it in Discord, or commit it to GitHub.
4. Under **OAuth2 → URL Generator**, select the `bot` and `applications.commands` scopes. Invite the bot to your Discord server. It only needs permission to view the target channel and send messages.
5. In Discord, enable **User Settings → Advanced → Developer Mode**. Right-click your Discord server and choose **Copy Server ID**.

No privileged Gateway intents are required for the current slash commands.

## 2. Configure the Apex Hosting server

1. Start the server once with the new AutoMarket JAR so it creates/updates `plugins/AutoMarket/config.yml`.
2. Stop the server before editing the configuration.
3. In the Apex panel's File Manager, open `plugins/AutoMarket/config.yml`.
4. Set the following values under the existing `discord:` section:

```yaml
discord:
  bot:
    enabled: true
    token: "YOUR_BOT_TOKEN"
    guild-id: "YOUR_DISCORD_SERVER_ID"
```

Keep the token private. Do not paste it into support chats, screenshots, or public configuration files.

5. Save the file and restart the Minecraft server. The bot should log in and register the slash commands in the configured Discord server.

## 3. Available commands

- `/price item` — current AutoMarket sell price for a material such as `DIAMOND`.
- `/balance player` — balance for a Minecraft player who is currently online.
- `/market` — featured market prices.
- `/server` — online player count and Minecraft version.
- `/automarket-help` — command list.

Command replies are ephemeral (visible only to the person who ran the command). The bot currently registers commands only in the configured Discord server.

## Troubleshooting

- If the bot does not start, check `discord.bot.enabled`, token, and guild ID.
- If it connects but cannot register commands, confirm the bot is in the selected Discord server and that the ID is the server ID, not the application ID.
- If Discord commands do not appear immediately, wait briefly and refresh/reopen Discord.
- The current `/balance` command checks online players only. Offline-player lookup and Discord-to-Minecraft account linking are not included yet.
- Existing Discord webhook notifications remain separate and continue to use their existing `discord.enabled` and `discord.webhook-url` settings.