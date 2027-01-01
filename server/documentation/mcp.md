# Let an AI agent use a phone

The server can offer a phone to an AI agent, such as Claude, through MCP (Model Context Protocol). The agent can then answer questions like "Where is the phone, and how full is its battery?" and do simple things with it.

## Make a link

1. Open **Admin > MCP** and press **Add MCP**.
2. Choose the phone. Leave *May control the phone* ticked, or clear it for an agent that should only look.
3. Press **Copy** beside the link, and add it to your agent as an MCP server of the type HTTP. In Claude Code:

   ```
   claude mcp add --transport http phone <the link>
   ```

Each phone has one link. **On** and **May control** count at once; the link stays the same. An agent that is connected sees new tools after it connects again.

## What an agent can do

| Tool | |
|---|---|
| `get_status` | Online or not, battery, network, location, cameras, recording, SOS and [events](../../web/documentation/events.md) |
| `get_alerts` | What the events noticed |
| `start_recording`, `stop_recording` | Record video with sound on the phone. *May control* only |
| `start_sos`, `stop_sos` | SOS as sound or light. *May control* only |
| `set_event` | Switch an event on or off. *May control* only |

It cannot see the video, the files or the messages of the phone, and it cannot open a shell.

## Which address

The link begins with the address at which you have opened the page. The agent must be able to reach it:

- An agent on the same computer can use `localhost`.
- An agent on another computer of your network needs the page opened at the address of the server.
- An agent in the cloud, such as the website of Claude, needs a server that the internet can reach, over HTTPS. See [Choose a setup](hosting.md).

## Keep it private

Whoever has the link can use the phone without a login. Over plain HTTP others in the network could read it. What the agent reads, also the location, goes to the company that runs the agent.

To end a link, press **Remove**; a new one is different. It also ends when the admin who made it is removed or gets a new password. **Admin > Activity** shows what agents did, as *AI agent of* that admin.
