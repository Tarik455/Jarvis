const { withAndroidManifest, withGradleProperties } = require('@expo/config-plugins');

function withUltronGemma(config) {
  config = withGradleProperties(config, (mod) => {
    const props = mod.modResults;
    const existing = props.find((item) => item.type === 'property' && item.key === 'android.kotlinVersion');
    if (existing) existing.value = '2.2.20';
    else props.push({ type: 'property', key: 'android.kotlinVersion', value: '2.2.20' });
    return mod;
  });

  return withAndroidManifest(config, (mod) => {
    const app = mod.modResults.manifest.application?.[0];
    if (!app) return mod;
    app['uses-native-library'] = app['uses-native-library'] || [];
    for (const name of ['libvndksupport.so', 'libOpenCL.so']) {
      if (!app['uses-native-library'].some((item) => item.$?.['android:name'] === name)) {
        app['uses-native-library'].push({
          $: { 'android:name': name, 'android:required': 'false' },
        });
      }
    }
    return mod;
  });
}

module.exports = withUltronGemma;
