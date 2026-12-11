const { withAndroidManifest } = require('@expo/config-plugins');

function withUltronVoice(config) {
  return withAndroidManifest(config, (mod) => {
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
    }
    return mod;
  });
}

module.exports = withUltronVoice;
