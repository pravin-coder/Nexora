import type { CapacitorConfig } from '@capacitor/cli';

const config: CapacitorConfig = {
  appId: 'com.nexora.mobile',
  appName: 'Nexora',
  webDir: '../web/dist',
  server: {
    androidScheme: 'https',
    allowNavigation: ['homeserver.tail9f57bb.ts.net'],
  },
  android: {
    allowMixedContent: false,
  },
};

export default config;
