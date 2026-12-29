# Development signing only

OmniCore DEV builds are signed in CI with a **private development keystore**
that lives only in GitHub Actions secrets:

- `OMNICORE_DEV_KEYSTORE_B64` — base64 of the PKCS12 keystore (alias `omnicore-dev`)
- `OMNICORE_DEV_KEYSTORE_PASSWORD` — keystore/key password

Workflows decode the secret at runtime into `build/signing/` and fail with a
clear error if a secret is missing. **Never commit the keystore, its base64,
or its password to this repository.**

History: until 2026-12-25 the DEV key was intentionally public
(`omnicore-dev.keystore.b64`, removed in the rotation). That key is retired:
builds signed with the new key cannot update over builds signed with the old
public key — uninstall the old DEV app once before installing a new-key build.

This is still a development key: never use it for Google Play, production
releases, or private distribution. Before a production/Play release, OmniCore
must switch to a private production upload/signing key (preferably with
Google Play App Signing) kept outside this repository.

Migration order: (1) create the two secrets, (2) update workflows to read
them, (3) remove the public keystore, (4) migrate stacked branches. Legacy
archived workflows that still reference the retired public key will fail if
re-run and should be deleted or migrated before reuse.
