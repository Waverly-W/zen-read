import { bindOfflineServiceWorker, type PrecacheManifest, type SwBuild, type SwScope } from '../src/offline/lifecycle';

declare const __WEB_BUILD__: SwBuild;
declare const __WEB_PRECACHE__: PrecacheManifest;

bindOfflineServiceWorker(globalThis as unknown as SwScope, 'reader', __WEB_BUILD__, __WEB_PRECACHE__);
