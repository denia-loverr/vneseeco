# vneseeco

A Minecraft economy plugin for Paper and Folia with interactive payment dialogs, offline transfers, SQLite or MySQL storage, and Vault integration.

## Installation

Build with Java 25 and `gradle build`. Install Vault and place `build/libs/vneseeco-1.0.jar` in the server's `plugins` directory. SQLite is the default. Configure MySQL in `plugins/vneseeco/database.yml` before switching storage backends.

PlaceholderAPI and ViaVersion are optional. ViaVersion enables client version detection for the inventory menu on clients older than 1.21.6.

## Commands

- `/balance` — Check your balance.
- `/pay` — Open the payment menu.
- `/pay <player> <amount>` — Send money, e.g. `/pay Steve 1.5K`.
- `/eco give|take|set <player> <amount>` — Manage a balance.
- `/eco reset <player>` — Reset a balance to zero.
- `/eco gui` — Preview the inventory menu without transferring money.

Administrative permissions: `vneseeco.admin` or `vneseeco.admin.<subcommand>`.

## License

[MIT](LICENSE) © 2026 Denia
