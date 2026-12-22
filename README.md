```text
 __  __               __  __  _____
|  \/  |  ___  _ __  |  \/  || ____|
| |\/| | / __|| '_ \ | |\/| ||  _|
| |  | || (__ | |_) || |  | || |___
|_|  |_| \___|| .__/ |_|  |_||_____|
              |_|
```

# McpME

An MCP server that lets an agent operate a MoWare business application the way a person does:
through the application's commands and pages, with that person's permissions.

McpME is a toolkit implementation of the MoWare DataUX runtime, next to the browser and desktop
toolkits. The application model stays unchanged. Where the other toolkits draw a window, McpME
hands the same content to the agent as data.

## Why

- **The agent sees what a person sees.** Pages, fields, tables and messages come from the same
  runtime that serves the user interface. Nothing is exposed that the application does not show.
- **The agent can do what that person may do.** Every permission check, validation and business
  rule of the application applies, because the agent goes through the same commands.
- **Every action is attributable.** The agent never works on its own account. It always acts on
  behalf of a signed-in person, and the application records it under that person's name.

## What an agent gets

Ten tools, the same for every application:

| Tool | Purpose |
| --- | --- |
| `get_overview` | Commands that can be started now, and the commands already open |
| `describe_command` | User documentation of the command behind an entry; for an entry of the start page also its parameters |
| `start_command` | Start a command from an entry; an entry of the start page also with your own parameter values |
| `get_state` | Page, messages, forms, tables, commands and conclusion actions of an open command |
| `get_rows` | Rows of a table by range or text search |
| `get_image` | The picture of an image field, as image content the model can look at |
| `set_fields` | Set form field values |
| `select_rows` | Set the row selection of a table |
| `conclude` | Run a conclusion action of the page, such as saving or moving on |
| `cancel_command` | Cancel an open command |
| `end_appinstance` | End an appinstance when the work in it is done |

A started command stays open under a handle (`agent1-k7f-c1qf`, `agent1-k7f-c2xm`, …: the appinstance, a
random part, a counter and two random letters; by the random part a handle of an earlier appinstance of
the same name is recognised and refused with an explanation, and the two letters keep the next handle
from being guessed).
An appinstance is an instance of the application that runs for the signed-in person, with its own open
commands. It does not belong to the MCP connection: it is still there after a reconnect. It ends when
the agent calls `end_appinstance`, or by itself after `EmptyAppInstanceIdleMinutes` without a call if
no command is open, after `AppInstanceIdleMinutes` otherwise. A person can have several, named `agent1` to
`agent<MaxAppInstancesPerUser>`, so that agents working in parallel, for example subagents, each take
their own; an agent names its appinstance with `appinstance` in every call that has no handle. Every tool that works in a command
takes that handle, so calls for different open commands can be sent together. Every changing tool
returns the state of the command it addressed or opened, so the agent does not have to ask again.
What the agent already got for that command and what is the same since is left out and only listed
under `unchanged`; `get_state` returns the complete state. Documents the application produces arrive as URLs, charts as their data. A file for an
upload field goes the other way over HTTP: the field carries a one-time URL the agent sends the
file to.

A session with an order application looks like this:

```text
start_command(label: "Search for orders")
get_rows(table: "Order", search: "order 77")              -> row76_k2p9
start_command(entry: "Order-1", table: "Order", rows: ["row76_k2p9"])
start_command(label: "Edit Order Position", table: "OrderPosition", rows: ["row2_x7k2"])
conclude(action: 964284453, fields: {"posValue": "42,50"})
start_command(label: "Print Order")                        -> order78.pdf
conclude(action: 190784468)                                -> saved
```

## Requirements

- Java 21 or newer
- Tomcat 11 (Jakarta Servlet 6.1)
- A MoWare installation: the runtime jars from the MoWare plugin and the generated classes of
  an application
- The [MCP Java SDK](https://github.com/modelcontextprotocol/java-sdk) and Nimbus JOSE + JWT,
  fetched by Gradle

McpME does not run without the MoWare platform. This repository contains the server only.

## Build and deploy

This project builds `mcpme.war`: the server without an application and without the runtime. The WAR
of an application is put together by an ant script of the MoWare platform,
`mcpme/assembly/build.xml`, with one target per application (`mcpmeSimpleone`, `mcpmeFuhrpark`,
`mcpmeFakereko`). The target names the application class, the configuration and the generated
classes. Gradle imports that script, so applications are built from here:

```sh
./gradlew deploy            # all applications
./gradlew deployFuhrpark    # one application
```

This packs the runtime jars into the plugin, builds `mcpme.war` and copies it into the plugin, has
ant build one WAR per application containing McpME, the runtime and the application, and copies it
to Tomcat. The WAR is named `<application>##<version>.war`; the version comes from the
`TestSetting` class of the application. The MCP endpoint is then at

```text
http://<host>:<port>/<application>/mcp
```

McpME holds no servlet session, so Tomcat sends every request to the newest deployed version. A
version deployed before keeps running beside it but is no longer reached; remove it from `webapps`.

The paths to the MoWare plugin, the platform sources and Tomcat are set in `gradle.properties`,
those of the applications in the ant script. The values are those of the development machine.

## Configuration

An application gets its own configuration (OFXConfig) with McpME's factories:

- `org.modellwerkstatt.mcpme.core.McpAppFactory` as application factory
- `org.modellwerkstatt.mcpme.print.McpPrintFactory` as print factory

Settings of the application factory:

| Setting | Default | Meaning |
| --- | --- | --- |
| `MaxRowsPerTable` | `100` | Rows of a table in one result |
| `MaxOpenCommands` | `3` | Commands that may be open side by side in one appinstance |
| `ShowFolded` | `true` | Include fields and columns the user interface folds away |
| `MaxAppInstancesPerUser` | `6` | Appinstances one person may have side by side, `agent1` to `agent6` |
| `AppInstanceIdleMinutes` | `60` | Minutes without a call after which an appinstance with open commands is closed |
| `EmptyAppInstanceIdleMinutes` | `3` | The same for an appinstance without open commands |
| `PublicUrl` | from the request | Address of the endpoint as clients see it |
| `TraceCalls` | `false` | Write every tool call with its arguments and the shortened answer to `mcpme.log` |

## Sign-in

Sign-in is separate from the rest of McpME. The servlet asks one `IMcpAuth` for the user of every
request and hands that person to the tool call, which works in an application instance of that
person; `McpmeServlet.service` documents the steps. The
configuration of the application must contain exactly one of these elements:

| Element | Sign-in |
| --- | --- |
| `org.modellwerkstatt.mcpme.auth.entraid.EntraIdMcpAuth` | Through Entra ID |
| `org.modellwerkstatt.mcpme.auth.demo.DemoMcpAuth` | None. An appinstance runs as the user given as its argument, or as the user a request names in the header `X-Demo-User`; the application decides whether it accepts that name. For development only. |

With `EntraIdMcpAuth`, McpME is an OAuth resource server. It checks the access token of every
request and answers `401` with a pointer to its metadata (RFC 9728). The element takes tenant,
client id and secret of the app registration, the scope, and where the user name comes from,
either a claim of the token or a Microsoft Graph query.

Two things to know when using Entra ID:

- Entra ID has no dynamic client registration. The MCP client needs a registered client id, for
  example `claude mcp add --transport http --client-id <id> --callback-port <port> ...`.
  If the app registration requires a secret (a confidential client, otherwise Entra ID answers
  `AADSTS7000218`), add `--client-secret`. The relay passes the secret on with the token request.
  One app registration can then serve as both the server and the client.
- Entra ID rejects the `resource` parameter MCP clients send unless it matches the application id
  URI. With `Relay` switched on, which is the default, McpME passes sign-in and token requests on
  to Entra ID without it.

MCP clients also look for the metadata at the root of the host. That is outside the web
application and needs a rewrite rule in Tomcat or in the reverse proxy.

## Documentation

The documentation is in German, in [`docu/`](docu):

- [`mcp-spezifikation.md`](docu/mcp-spezifikation.md): the specification, with the decisions
  taken and the findings from testing
- [`toolkit-schnittstelle.md`](docu/toolkit-schnittstelle.md) and the other `toolkit-*.md`
  files: the toolkit interface of the runtime that McpME implements

## Status

McpME is a working prototype. It has been tested against one sample application with Claude Code
as the agent, including sign-in through an Entra ID test tenant. It has not run against a
production application.

Known gaps:

- File upload is tested with `curl` only, not with an agent.
- The user name through Microsoft Graph is implemented but untested.
- Image fields and `get_image` are tested with `curl` only, not with an agent. Links are untested.
- The URLs of generated documents are not protected by McpME.
