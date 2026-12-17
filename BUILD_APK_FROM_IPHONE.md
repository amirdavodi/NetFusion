# Build a test APK in the cloud (no PC required)

1. Sign in to GitHub or create an account.
2. Create a new empty repository.
3. On the repository page, choose **Add file → Upload files**.
4. Extract this ZIP, then upload the contents of the project folder, including `.github/workflows/build-apk.yml`. If using an iPhone, open GitHub in Safari and select **Request Desktop Website** if needed.
5. Commit the files to the `main` branch.
6. Open the **Actions** tab and select **Build NetFusion APK**. If it did not start automatically, press **Run workflow**.
7. When the run finishes successfully, open it and download the artifact named **NetFusion-debug-apk**.
8. Extract that downloaded ZIP. Tap `app-debug.apk` on the Android phone to install it. Allow installation from the browser/files app if Android asks.

## Important
This is a debug APK for testing the current dashboard UI, not a production-signed release. Speed, ping, jitter and packet-loss values are placeholders. Multi-internet bonding is not implemented yet.

App ID: `com.netfusion.app`  
Minimum Android: 8.0 (API 26)
