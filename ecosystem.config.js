// The development app under pm2, instead of `npm run dev` in a terminal. See the README.
//   pm2 start ecosystem.config.js
// It takes DISPLAY and the like from the terminal you start it in. `pm2 save` would write all of
// that environment to a file in ~/.pm2, tokens included.
module.exports = {
  apps: [
    {
      name: "akashi-dev",
      script: "scripts/dev.mjs",
      cwd: __dirname,
      // dev.mjs stops the compiler and the app itself. Were they sent a signal by pm2 as well,
      // the app would end at the second one, without saving the graph.
      treekill: false,
      kill_timeout: 60000, // saving a large graph takes a while
      watch: false, // what changes is hot reloaded
      autorestart: false, // no windows that open by themselves
      time: true,
    },
  ],
};
