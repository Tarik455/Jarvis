const fs = require('fs');
const path = require('path');
const { withAndroidManifest, withDangerousMod, withSettingsGradle, withProjectBuildGradle } = require('@expo/config-plugins');

function withUltronVoice(config) {
  let jitpackRegisteredInSettings = false;
  config = withSettingsGradle(config, (mod) => {
    let contents = mod.modResults.contents;
    if (!contents.includes('https://jitpack.io')) {
      const pattern = /(dependencyResolutionManagement\\s*\\{[\\s\\S]*?repositories\\s*\\{)/;
      if (pattern.test(contents)) {
        contents = contents.replace(pattern, `$1
      maven { url 'https://jitpack.io' }`);
        mod.modResults.contents = contents;
        jitpackRegisteredInSettings = true;
      }
    } else {
      jitpackRegisteredInSettings = true;
    }
    return mod;
  });

  config = withProjectBuildGradle(config, (mod) => {
    let contents = mod.modResults.contents;
    if (!jitpackRegisteredInSettings && !contents.includes('https://jitpack.io')) {
      const pattern = /(allprojects\\s*\\{[\\s\\S]*?repositories\\s*\\{)/;
      if (pattern.test(contents)) {
        contents = contents.replace(pattern, `$1
        maven { url 'https://jitpack.io' }`);
      } else {
        contents += `\\nallprojects { repositories { maven { url 'https://jitpack.io' } } }\\n`;
      }
      mod.modResults.contents = contents;
    }
    return mod;
  });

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
    manifest.queries = manifest.queries || [];
    if (!manifest.queries.some((item) => item.intent?.some((intent) => intent.category?.some((category) => category.$?.['android:name'] === 'android.intent.category.LAUNCHER')))) {
      manifest.queries.push({
        intent: [{
          action: [{ $: { 'android:name': 'android.intent.action.MAIN' } }],
          category: [{ $: { 'android:name': 'android.intent.category.LAUNCHER' } }],
        }],
      });
    }
    if (!manifest.queries.some((item) => item.intent?.some((intent) => intent.action?.some((action) => action.$?.['android:name'] === 'android.speech.RecognitionService')))) {
      manifest.queries.push({ intent: [{ action: [{ $: { 'android:name': 'android.speech.RecognitionService' } }] }] });
    }
    const app = manifest.application?.[0];
    if (app) {
      app.service = app.service || [];
      const serviceName = 'com.tarik.ultron.voice.UltronWakeWordService';
      const notificationServiceName = 'com.tarik.ultron.voice.UltronNotificationListenerService';
      const accessibilityServiceName = 'com.tarik.ultron.voice.UltronCallAccessibilityService';
      if (!app.service.some((item) => item.$['android:name'] === notificationServiceName)) {
        app.service.push({
          $: {
            'android:name': notificationServiceName,
            'android:label': 'ULTRON bildirim okuyucu',
            'android:permission': 'android.permission.BIND_NOTIFICATION_LISTENER_SERVICE',
            'android:exported': 'false',
          },
          'intent-filter': [{
            action: [{ $: { 'android:name': 'android.service.notification.NotificationListenerService' } }],
          }],
        });
      }
      if (!app.service.some((item) => item.$['android:name'] === serviceName)) {
        app.service.push({
          $: {
            'android:name': serviceName,
            'android:exported': 'false',
            'android:foregroundServiceType': 'microphone',
            'android:stopWithTask': 'false',
          },
        });
      }
      if (!app.service.some((item) => item.$['android:name'] === accessibilityServiceName)) {
        app.service.push({
          $: {
            'android:name': accessibilityServiceName,
            'android:label': 'ULTRON gelen arama ekranı asistanı',
            'android:permission': 'android.permission.BIND_ACCESSIBILITY_SERVICE',
            'android:exported': 'true',
          },
          'intent-filter': [{
            action: [{ $: { 'android:name': 'android.accessibilityservice.AccessibilityService' } }],
          }],
          'meta-data': [{
            $: {
              'android:name': 'android.accessibilityservice',
              'android:resource': '@xml/ultron_call_accessibility',
            },
          }],
        });
      }
    }
    return mod;
  });

  return withDangerousMod(config, ['android', async (mod) => {
    const xmlDir = path.join(mod.modRequest.platformProjectRoot, 'app', 'src', 'main', 'res', 'xml');
    fs.mkdirSync(xmlDir, { recursive: true });
    const xml = `<?xml version="1.0" encoding="utf-8"?>
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeWindowStateChanged|typeWindowContentChanged"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:notificationTimeout="100"
    android:canRetrieveWindowContent="true"
    android:description="@string/app_name"
    android:packageNames="com.samsung.android.dialer,com.samsung.android.incallui,com.google.android.dialer,com.android.dialer" />`;
    fs.writeFileSync(path.join(xmlDir, 'ultron_call_accessibility.xml'), xml, 'utf8');
    return mod;
  }]);
}

module.exports = withUltronVoice;
