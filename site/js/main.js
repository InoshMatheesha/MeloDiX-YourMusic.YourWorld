// main.js - Entry point: the shared analysis frame first, then the scenes, the UI, and the frame loop.
import { start } from './engine.js';
import { initPlayer, applyAmbient, setDynamic, readTheme } from './player.js';
import { heroScene, searchScene, karaokeScene, shapeScene, coverflow, pocketScene, chromeScene, cursorScene } from './scenes.js';
import { initStudio } from './studio.js';
import { initTheme, initAccent, initMenu, initFaq, initReveal, initPointerFx, initLangRoll, initPhone, initRelease, initEasterEgg } from './ui.js';

readTheme();
initPlayer(); // registers the analysis scene, so it runs before every canvas each frame
heroScene();
searchScene();
initStudio();
karaokeScene();
shapeScene();
coverflow();
pocketScene();
chromeScene();
cursorScene();

initTheme(() => { readTheme(); applyAmbient(); });
initAccent(() => applyAmbient(), (on) => setDynamic(on));
initMenu();
initFaq();
initReveal();
initPointerFx();
initLangRoll();
initPhone();
initRelease();
initEasterEgg();

start();
