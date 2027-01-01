# Let an AI agent use your phones

The server can offer a phone to an AI agent, such as Claude, through MCP (Model Context Protocol). The agent can then answer questions like "Where is the phone, and how full is its battery?" and do things with it.

## Make a link

1. Open **Admin > MCP** and press **Add MCP**.
2. Choose what the link is for:
   - **Several phones**: one link for all phones that you tick. The agent asks for the list and picks the right one. Press **Choose phones** later to change the ticks; a new phone is not ticked by itself.
   - **Only** one phone: the agent sees nothing of the others.

   Tick what the agent may do. Without any tick it only looks at the state of the phone.
   - **Control**: what an operator can do, such as live video, recording, SOS, events and serial devices.
   - **Take pictures**: with the cameras of the phone.
   - **Read files**: folders, text and picture files. The user of the phone must also turn on files in the app.
   - **Run shell commands**: also needs *Allow remote shell* in the app.
3. Press **Copy** beside the link. Opened in a browser, the link itself says how to add it, so you can also send it to somebody. Add it to your agent as an MCP server of the type HTTP. In Claude Code:

   ```
   claude mcp add --transport http phone <the link>
   ```

There is one link for several phones, and one for each single phone. **On** and what you change under **Access** count at once; the link stays the same. An agent that is connected sees new tools after it connects again.

## What an agent can do

| Tool | |
|---|---|
| `list_phones` | The phones of the link, and which are online. Only with a link for several phones |
| `get_status` | Online or not, battery, network, location, cameras, live video, recording, serial devices, SOS and [events](../../web/documentation/events.md) |
| `get_alerts` | What the events noticed |
| `wait_for_alert` | Waits up to 45 seconds for the next alert |
| `get_history` | Battery, network, signal and location over time |
| `get_route` | Where the phone went, for up to 24 hours |
| `get_device` | Model, Android version, memory, storage and mobile cells |
| `get_cameras` | Sizes and frame rates of each camera, and which can record together |
| `get_commands` | What people and agents did with the phone. Not what was typed in a shell or which files were opened, and without names of users |
| `get_guide` | The skills below, for agents that do not know skills |
| `start_video`, `stop_video` | Live video in the page that you have open, with the cameras, layout, mode, size and sound you ask for. *Control* only |
| `change_video` | Other cameras, layout, bitrate, pause, rotation and microphone while it runs. *Control* only |
| `open_serial_device`, `close_serial_device` | Connect a USB or Bluetooth serial device. The agent does not get its data. *Control* only |
| `start_recording`, `stop_recording` | Record video with one camera or several, in the size, frame rate and bitrate you ask for. *Control* only |
| `set_camera` | Light and zoom while a camera runs. *Control* only |
| `start_sos`, `stop_sos` | SOS as sound or light. *Control* only |
| `set_event` | Switch an event on or off. *Control* only |
| `save_event`, `remove_event` | Add, change or remove an event, also with a circle or a fence as its area. *Control* only |
| `take_photo` | Takes a picture, also while the phone streams or records. *Take pictures* only |
| `list_files`, `read_file`, `view_picture` | Folders, text files and picture files. *Read files* only |
| `run_command` | One command in Android's shell, with the few rights of the app, for up to 40 seconds. *Run shell commands* only |

Live video needs a browser. Open the phone in the web page first, signed in as the admin who made the link; the video then starts there. The agent does not see it, and it never changes or stops the video of somebody else.

It never gets messages, calls, notifications or contacts through these tools. A picture file can of course show anything, such as a screenshot of a chat.

Nothing of pictures, files and output is stored on the server. **Admin > Activity** shows each picture, file and command. While an admin uses the files or the shell of a phone, agents have to wait.

History and route need the telemetry log, which is on unless an admin switched it off.

## Skills

The link brings guides for whole tasks. Nobody needs to install anything: just ask, for example "Check my phone".

| Skill | |
|---|---|
| `check-phone` | Is the phone fine, and what needs attention? |
| `phone-report` | A report about a day or another time |
| `watch-phone` | Watch for a while and tell you when something happens |
| `show-video` | Live video in your page. *Control* only |
| `find-phone` | Find a lost phone. *Control* only |
| `record-video` | Record, and make sure that it runs. *Control* only |
| `set-up-alerts` | Turn a wish into events. *Control* only |
| `look-around` | See what is around the phone. *Take pictures* only |
| `find-files` | Find and read files. *Read files* only |
| `run-commands` | Examine a problem with commands. *Run shell commands* only |

Agents take them in the way they know: as skills, as prompts (in Claude Code, type `/` and the name), as resources, or with the tool `get_guide`.

## Which address

The link begins with the address at which you have opened the page. The agent must be able to reach it:

- An agent on the same computer can use `localhost`.
- An agent on another computer of your network needs the page opened at the address of the server.
- An agent in the cloud, such as the website of Claude, needs a server that the internet can reach, over HTTPS. See [Choose a setup](hosting.md).

## Keep it private

Whoever has the link can use the phone without a login or password, also its files and shell if you ticked them. Tick only what is needed, and use HTTPS outside a trusted network. Over plain HTTP others in the network could read it. What the agent reads, also the location, pictures and files, goes to the company that runs the agent.

To end a link, press **Remove**; a new one is different. It also ends when the admin who made it is removed or gets a new password. **Admin > Activity** shows what agents did, as *AI agent of* that admin.
