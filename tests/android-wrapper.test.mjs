import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

const root = new URL('..', import.meta.url).pathname.replace(/\/$/, '');
const manifest = fs.readFileSync(`${root}/android/app/src/main/AndroidManifest.xml`, 'utf8');
const activity = fs.readFileSync(`${root}/android/app/src/main/java/com/ultradre/eckovp/MainActivity.java`, 'utf8');
const builder = fs.readFileSync(`${root}/android/build-apk.sh`, 'utf8');

test('Android package supports Android 12+ and launches Ecko VP', () => {
  assert.match(manifest, /package="com\.ultradre\.eckovp"/);
  assert.match(manifest, /android:minSdkVersion="31"/);
  assert.match(manifest, /android:targetSdkVersion="35"/);
  assert.match(manifest, /android\.permission\.INTERNET/);
  assert.match(manifest, /android\.permission\.CAMERA/);
  assert.match(manifest, /android:name="\.MainActivity"[\s\S]*?android:exported="true"/);
});

test('Android shell hosts the bundled PWA on loopback and preserves browser storage features', () => {
  assert.match(activity, /127\.0\.0\.1/);
  assert.match(activity, /startAssetServer\(\)/);
  assert.match(activity, /setJavaScriptEnabled\(true\)/);
  assert.match(activity, /setDomStorageEnabled\(true\)/);
  assert.match(activity, /ServiceWorkerController/);
  assert.match(activity, /onShowFileChooser/);
  assert.match(activity, /onPermissionRequest/);
});

test('APK builder packages current web assets and signs the sideloadable APK', () => {
  assert.match(builder, /for file in index\.html styles\.css script\.js service-worker\.js manifest\.json/);
  assert.match(builder, /cp "\$ROOT\/\$file"/);
  assert.match(builder, /--min-sdk-version "\$MIN_API_LEVEL"/);
  assert.match(builder, /--v3-signing-enabled true/);
  assert.match(builder, /artifacts\/Ecko-VP-Android\.apk/);
});
