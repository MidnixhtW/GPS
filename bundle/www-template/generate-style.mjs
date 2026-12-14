// Generates style.json from @protomaps/basemaps 5.7.2 (see ../README.md, "Map style").
import { layers, namedFlavor } from "@protomaps/basemaps";
const style = {
  version: 8,
  sources: {
    protomaps: {
      type: "vector",
      attribution:
        '<a href="https://github.com/protomaps/basemaps">Protomaps</a> © <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>',
      url: "{TILES_URL}",
    },
  },
  layers: layers("protomaps", namedFlavor("light"), { lang: "en" }),
  glyphs: "{ASSETS_URL}/fonts/{fontstack}/{range}.pbf",
  sprite: "{ASSETS_URL}/sprites/v4/light",
};
process.stdout.write(JSON.stringify(style, null, 2) + "\n");
