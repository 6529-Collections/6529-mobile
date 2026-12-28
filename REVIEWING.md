# Reviewing a Mobile change

Check how the change affects someone using the installed app. Compare production and staging. Record the platform, runtime and build variant for each result.

| Area | What to check |
| --- | --- |
| Links and navigation | Open a Wave from a cold start and while the app is active. Check Back, sign out and a switch between profiles. |
| Native bridge | Verify which document and frame can invoke each plugin. Check the local iOS origin tests and the Android equivalent where applicable. |
| Photos, files and notifications | Try permission granted, denied and cancelled. Check that a notification opens the intended account and destination. |
| Offline use | Disconnect during launch, open the offline page and reconnect. Check draft recovery. |
| Website changes | Exercise the affected flow against the corresponding website version. Check the iOS purchase restrictions. |
| Build configuration | Compare the app identifier, scheme, site, user agent, icons and Firebase sample for both environments. Confirm the optional reader stays out of release builds. |

## Check the account boundary

For changes to the [staging reader](docs/reader.md), try an account switch while the consent prompt is open and again after approval but before navigation. A response for the old selection must never open a Wave in the new one. Repeat with a slow response and a cancelled prompt. Check ordinary notification handling in a build without the native provider.

For [file actions](docs/plugins.md), verify both the source file and the final destination. Check whether the caller can tell a cancelled share from a failed import and whether a copy remains after the cache clears.

## Before merging

Review CI output and any unresolved conversations on the latest revision. Check dependency and workflow changes against the expected platform requirements. Verify test coverage for failure paths. Keep sensitive evidence in the [security report](SECURITY.md).

Use the common maintainer merge helper described in [AGENTS.md](AGENTS.md). Review another contributor’s change before merging. Never approve your own pull request.
