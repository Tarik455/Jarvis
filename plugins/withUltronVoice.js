const { withAndroidManifest, withAppBuildGradle } = require('@expo/config-plugins');

function withUltronVoice(config) {
  config = withAndroidManifest(config, (mod) => {
    const manifest = mod.modResults.manifest;
    manifest['uses-permission'] = manifest['uses-permission'] || [];
    const permissions = [
      'android.permission.RECORD_AUDIO',
      'android.permission.FOREGROUND_SERVICE',
      'android.permission.FOREGROUND_SERVICE_MICROPHONE',
      'android.permission.POST_NOTIFICATIONS',
    ];
    for (const name of permissions) {
      if (!manifest['uses-permission'].some((item) => item.$['android:name'] === name)) {
        manifest['uses-permission'].push({ $: { 'android:name': name } });
      }
    }
    const app = manifest.application?.[0];
    if (app) {
      app.service = app.service || [];
      if (!app.service.some((item) => item.$['android:name'] === '.UltronWakeWordService')) {
        app.service.push({
          $: {
            'android:name': 'com.tarik.ultron.voice.UltronWakeWordService',
            'android:exported': 'false',
            'android:foregroundServiceType': 'microphone',
            'android:stopWithTask': 'false',
          },
        });
      }
    }
    return mod;
  });

  config = withAppBuildGradle(config, (mod) => {
    const dependency = 'implementation "com.alphacephei:vosk-android:0.3.47"';
    if (!mod.modResults.contents.includes('com.alphacephei:vosk-android')) {
      mod.modResults.contents = mod.modResults.contents.replace(
        /dependencies\s*\{/,
        (match) => match + '\n    ' + dependency
      );
    }
    return mod;
  });
  return config;
}

module.exports = withUltronVoice;
