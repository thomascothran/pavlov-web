import { defineConfig } from "vite";
import squint from "squint-cljs/vite";

export default defineConfig({
  base: "/js/",
  plugins: [squint()],
  build: {
    outDir: "resources/pavlov_data_grid_public/js",
    emptyOutDir: true,
    rollupOptions: {
      output: {
        entryFileNames: "main.js",
        chunkFileNames: "chunks/[name]-[hash].js",
        assetFileNames: "assets/[name]-[hash][extname]",
      },
    },
  },
});
