# Authorisation Analyser

Tests access control across several accounts at once. Each account is signed in in a browser of its own,
shown in a tab of the tool. While the tool runs, every request the master account's browser makes is sent
again for each other account, with that account's own session, and the responses are compared in a matrix.

It is installed with OSERT Suite and appears as the **Authorisation** tab, after Locator.

## Using it

1. Type the address of the login page into **URL** and press Enter. Two accounts open, each in its own
   tab with a browser of its own; **Add account** gives more.
2. Sign each account in, in its tab. The first account is the master. A right-click on a tab, or its
   **Menu**, makes another the master.
3. Click **Scope** and choose what is tested. Nothing is in scope until it is chosen.
4. Optional: click **Identifier** and select the token claim or cookie that names each account, or
   double-click a tab to rename it.
5. Click **Start** and use the application in the master's tab. The other browsers follow it to every
   page, and each request in scope is sent once for every account.
6. Read the **Auth matrix** tab. The newest request is at the top and is selected as it arrives; every
   account's response to the selected request is shown side by side underneath.

Before Start, an address typed into **URL** opens in every browser. After Start it opens in the master's,
and the others follow.

## Scope

Scope is always the tester's choice.

- **Use suite scope [defined in Target tab]** takes the scope already set in Target.
- **Use custom scope** takes the places moved to the right-hand list. The left-hand list holds every
  place OSERT Suite has met, from the site map and from the tool's own browsers, with its request count
  and whether it was sent something that carries a session. A place is named as the site map names it,
  with its scheme and port: `https://api.example.com`, `http://127.0.0.1:8000`.

### Session headers

Each place in scope has its own session headers, shown when the place is selected: every header it was
sent, the master's value, and whether the accounts' browsers sent different values.

A request sent for an account is the master's request, unchanged, except the headers ticked for the place
it goes to: each is replaced by the account's own value from its own browser, or removed when the account
has none. A header that is not ticked is sent as the master sent it.

Cookie and Authorization are ticked when a place is put in scope, since most applications use one of them.
Either can be unticked, and any other header ticked, such as an API key.

A common arrangement is a website that signs in with a cookie and an API on another host that takes a
token: tick Cookie for the website and Authorization for the API.

## Reading the matrix

| Cell | Meaning |
|---|---|
| Baseline | The master's own response, which the others are compared with |
| Same | The same status and the same body as the master's |
| Similar | The same status and another body: the account was not refused, and what it was given is to be looked at |
| Different | Another status than the master's |
| N/A | The request could not be sent, or the account's browser is closed |

Each cell shows the status and the length of the body. A cell's tooltip, and the heading over its response,
say when an account had no value for a ticked header and was sent without it.

Each account's tab carries a square in the colour of its last result. It clears when the master makes a
new request and returns with the result.

**Unauthenticated** adds a column, and a tab with a browser nobody is signed in to: each request is also
sent with its place's ticked headers removed.

**Detach** moves the matrix into a window of its own, for a second screen.

**Export** writes the matrix as an HTML report in which each cell opens its request and response, as CSV,
or as JSON.

## Settings

| Setting | Effect |
|---|---|
| Sync navigation to the master | While running, the other browsers go to each page the master opens, a sign-out link included |
| Replay page loads | Send the pages the master opens again, as well as the requests its pages make |
| Skip duplicate requests | Leave out a request whose method, address and body are already in the matrix |
| Safe methods only (GET, HEAD, OPTIONS) | Unticked, a request that changes something is sent once for every account |
| Follow redirects | Follow a redirect and compare the final responses |

## Limits

- What identifies the user inside the address or the body of a request (a token in a form, an identifier
  in a path) is sent as the master sent it.
- A token that is valid once is refused on the second use, for every account.
- A request that is signed over its contents cannot be sent for another account by replacing a header.
- A tab shows a real browser that has no window. Choosing a file to upload, or a hardware key, is done
  after **Menu > Open in separate window**.

## What it does on the computer

- Each account's profile is a folder under `~/.osertsuite/authorisation-analyser/profiles/`. Removing an
  account deletes its folder.
- Each browser is started by OSERT Suite with its DevTools port on the loopback address; the extension
  connects to it there to show the page, to read cookies and to see the requests.
- Requests are sent by OSERT Suite's own client, so the upstream proxy and network settings apply. The
  credentials saved under Settings > Network are never used for them.

Use it only against systems you are authorised to test.
