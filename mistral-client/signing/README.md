# Mistral Research release signing

The encrypted recovery archive preserves the signing key used for Mistral Research 1.5.
The APK uses application ID `org.morin.mistralchat` and key alias `release`.
The release workflow verifies the original certificate's SHA-256 fingerprint.

Store only the encrypted archive in Git. Keep the recovery passphrase in the owner's
private recovery file or password manager. To enable automated Release builds, add only
that passphrase as the repository Actions secret `MISTRAL_SIGNING_BACKUP_PASSPHRASE`.

For local recovery with Node.js 20+, run these commands from `mistral-client`
using private paths:

```sh
umask 077
node signing/signing-backup.mjs decrypt signing/release-key.enc.json \
  /private/recovered-signing.zip /private/MistralResearch-SIGNING-RECOVERY-SECRET.txt
```

Extract the archive into a private directory. Set `APK_KEYSTORE` to the path of
`release.jks` and read `APK_PASSWORD` from `keystore-password.txt` in the shell
before invoking `gradle :app:assembleRelease`. Remove decrypted temporary copies
after signing. Future updates must retain the app ID and signing identity and
increase the Android version code.
