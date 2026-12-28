# Reporting a security issue

6529 Mobile connects the website to native features on iOS and Android. If you find a security issue, use [Report a vulnerability](https://github.com/6529-Collections/6529-mobile/security/advisories/new) or send a direct message to the project owner, `@punk6529`, on [6529.io](https://6529.io).

Keep the report out of public issues, pull requests and Waves. Include the commit or app version, platform, OS version, expected behavior, observed behavior and steps to reproduce with a test account. Describe the potential impact on users and their data.

Remove wallet addresses, notifications, private messages and personal details from evidence. Never send keys, recovery phrases, cookies, credentials, device tokens or signing files. Use an account and device you control.

## What to include for Mobile

For a [bridge issue](docs/plugins.md), identify the plugin, the page that invoked it and whether the call came from the main document or an embedded frame. For a link or notification, describe whether the app was cold, active or returning from the background. Use fictitious profile names to explain an account switch. Report any connection to the [experimental reader](docs/reader.md) and whether the build included an account provider.

## Public builds

Public builds use sample Firebase data. The maintainers handle official signing and store submissions separately. Public pull requests need no signing credentials. The production scheme connects to the live website. Use a simulator or a spare device with no personal accounts.
