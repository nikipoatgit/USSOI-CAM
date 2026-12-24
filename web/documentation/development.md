# Browser interface

The ground station serves this interface; there is nothing to install. It is written in React and built with Vite. To use it, see [Start the ground station](../../server/documentation/start.md).

## Work on it

Start the ground station on port 8080, then run in `web/`:

```bash
npm ci
npm run dev
```

The page reloads by itself after a change. Before you commit:

```bash
npm run lint
npm test
npm run build
```

`web/dist` is what the ground station serves, so commit it together with your change.

Details are in [web/CLAUDE.md](https://github.com/nikipoatgit/USSOI-CAM/blob/main/web/CLAUDE.md).
