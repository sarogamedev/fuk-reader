# Connect the app to your Google Drive

You do this once. It creates the IDs that let Google recognise the app. Menu names are from the Google Cloud console and may move around a little.

## 1. Create the project

1. Open <https://console.cloud.google.com/projectcreate>, name the project (for example `fuk-reader`) and create it.
2. Open <https://console.cloud.google.com/apis/library/drive.googleapis.com>, check that your new project is selected at the top, and press **Enable**.

## 2. Describe the app

1. Open <https://console.cloud.google.com/auth/overview> and press **Get started**.
2. Enter an app name and your email. For the audience choose **External**.
3. Under **Data Access**, add these two scopes:
   - `https://www.googleapis.com/auth/drive.readonly` – read your comics
   - `https://www.googleapis.com/auth/drive.appdata` – store your reading position in a hidden file
4. Under **Audience**, press **Publish app** so the status is **In production**.

Don't skip step 4. While an app is in *Testing*, Google signs everyone out after 7 days. You don't need to send it for verification: an unverified app works for up to 100 people, who see a "Google hasn't verified this app" page once. Choose **Advanced → Go to … (unsafe)** there.

## 3. Mac and Windows client ID

1. Open <https://console.cloud.google.com/auth/clients> and press **Create client**. Application type: **Desktop app**.
2. Copy the client ID and secret into `local.properties` in the project folder. That file is ignored by git.

   ```
   google.desktop.clientId=1234-abc.apps.googleusercontent.com
   google.desktop.clientSecret=GOCSPX-…
   ```

3. Build the Mac app again (see the README). For Windows, put the same two values in the GitHub repository's secrets.

## 4. Android client ID

Use the **same project**, so both devices share the hidden file with your reading position.

1. Print the fingerprint of the key that signs your builds:

   ```
   /opt/homebrew/opt/openjdk@17/bin/keytool -list -v -keystore ~/.android/debug.keystore -storepass android | grep SHA1
   ```

2. Create another client. Application type: **Android**, package name `saro.app.fukreader`, and paste the SHA-1 fingerprint.

There is nothing to copy into the app: Google recognises it by its package name and key. It can take a few minutes to start working.

The APK is signed with this computer's debug key unless `local.properties` names your own (`release.storeFile`, `release.storePassword`, `release.keyAlias`, `release.keyPassword`). With another key, add an Android client for its fingerprint too.

## If something goes wrong

| You see | Do this |
|---|---|
| "Google sign-in isn't set up yet" (Mac, Windows) | Fill in `local.properties`, then rebuild. |
| "Google doesn't know this build of the app yet" (Android) | The package name or SHA-1 doesn't match. Repeat part 4. |
| "The app needs permission to see your Drive files" | The Drive box was left unticked. Connect again and tick it. |
| Signed out every week | The app is still in *Testing*. Repeat part 2, step 4. |
