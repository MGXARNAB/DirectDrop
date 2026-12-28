<div align="center">

<h1>DirectDrop</h1>

<p>Local Wi-Fi and hotspot file sharing and media streaming between Android and desktop PCs (Linux, Windows, macOS). No cloud uploads, no external Python packages.</p>

<p>
  <a href="https://github.com/MGXARNAB/DirectDrop/releases/latest">
    <img src="https://img.shields.io/badge/Release-v2.1.1-3DDC84?style=flat-square" alt="Release v2.1.1" />
  </a>
  <a href="https://mgxarnab.github.io/DirectDrop/">
    <img src="https://img.shields.io/badge/Web%20UI-Desktop-005F94?style=flat-square" alt="Desktop Web UI" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-2E7D32?style=flat-square" alt="License: GPL-3.0" />
  </a>
</p>

</div>

---

<h2>How to Run</h2>

<h3>Android (Native App)</h3>

<ol>
  <li>Download <code>DirectDrop-v2.1.1.apk</code> (~346 KB) from <a href="https://github.com/MGXARNAB/DirectDrop/releases/latest">Releases</a>.</li>
  <li>Install the APK (uninstall older debug builds first).</li>
  <li>Connect to Wi-Fi or a hotspot and open the app.</li>
</ol>

<h3>Linux / macOS (Desktop Only)</h3>

<pre><code>git clone https://github.com/MGXARNAB/DirectDrop.git
cd DirectDrop
chmod +x desktop/launch-linux.sh
./desktop/launch-linux.sh</code></pre>

<h3>Windows 10 / 11 (Desktop Only)</h3>

<ol>
  <li>Install <a href="https://www.python.org/downloads/">Python 3.8+</a> with <strong>Add Python to PATH</strong> enabled.</li>
  <li>Download the repo or <code>DirectDrop-PC-v2.1.1.zip</code> from Releases and run <code>desktop\launch-windows.bat</code> (or <code>python desktop\run.py</code>).</li>
</ol>

<p>By default, <code>desktop/run.py</code> starts the local LAN server on port <code>8765</code> and opens the desktop Web UI in a chromeless browser window. The <a href="https://mgxarnab.github.io/DirectDrop/">GitHub Pages UI</a> also auto-detects a running local desktop server on port <code>8765</code>. Mobile devices are redirected to use the native Android app.</p>

<h2>CLI Options (<code>desktop/run.py</code>)</h2>

<table>
  <thead>
    <tr>
      <th>Flag</th>
      <th>Effect</th>
    </tr>
  </thead>
  <tbody>
    <tr><td><code>--fullscreen</code></td><td>Open directly in edge-to-edge fullscreen (<code>F11</code> toggles anytime).</td></tr>
    <tr><td><code>--browser</code></td><td>Open in a normal browser tab instead of an app window.</td></tr>
    <tr><td><code>--headless</code></td><td>Run server and LAN discovery in the terminal with no UI window.</td></tr>
    <tr><td><code>--tk</code></td><td>Launch the optional Tkinter window instead of the Web UI.</td></tr>
    <tr><td><code>--port &lt;n&gt;</code></td><td>Use a custom HTTP port (default: <code>8765</code>).</td></tr>
    <tr><td><code>--share &lt;dir&gt;</code></td><td>Add a shared folder on startup (repeatable).</td></tr>
    <tr><td><code>--drive-password &lt;pw&gt;</code></td><td>Require a password for shared folders and <code>curl</code> routes.</td></tr>
    <tr><td><code>--pin &lt;code&gt;</code></td><td>Require a Receive PIN before accepting incoming transfers.</td></tr>
    <tr><td><code>--read-only</code></td><td>Disable uploads, clipboard pastes, and deletes in shared folders.</td></tr>
    <tr><td><code>--ip-approve</code></td><td>Require manual Allow/Block approval for LAN browser clients.</td></tr>
  </tbody>
</table>

<h2>Features</h2>

<ul>
  <li><strong>Cross-Connect:</strong> Native Android app, desktop PC Web UI/server, and <code>curl</code> CLI work together over the same Wi-Fi or hotspot.</li>
  <li><strong>LAN Discovery:</strong> UDP broadcast (<code>41876</code>), multicast (<code>224.0.0.167:53317</code>), and a <code>/24</code> HTTP subnet scan fallback.</li>
  <li><strong>Local Access Controls:</strong> Receive PIN / passcode (inspired by LocalSend), Accept/Decline prompts with per-file selection, Quick Save (<code>off</code> / <code>trusted</code> / <code>all</code>), QR pairing, shared folder password, read-only mode, and IP approval. Built for trusted local networks and personal hotspots.</li>
  <li><strong>Shared Folders &amp; Streaming:</strong> Multi-root folder sharing, search, file type filters, HTTP <code>206 Partial Content</code> video/audio playback, on-the-fly streaming ZIP downloads, drag-and-drop uploads, clipboard paste, and <code>curl</code> <code>GET</code> / <code>PUT</code> / <code>DELETE</code>.</li>
  <li><strong>Desktop Fullscreen Mode:</strong> Edge-to-edge fullscreen toggle (<code>F11</code>) in both local and GitHub Pages modes.</li>
</ul>

<h2>Why Local-Only?</h2>

<p>Cross-network P2P transfers (mobile data to Wi-Fi) need TURN relay servers to get past carrier firewalls and CGNAT, and running reliable TURN servers costs money. Rather than shipping an unreliable internet mode or paying for relays, DirectDrop stays free and local-only at full Wi-Fi/Ethernet speed.</p>

<h2>Repository Structure</h2>

<pre><code>DirectDrop/
├── android/               # Native Android app (Java / Android SDK)
├── desktop/               # Desktop LAN server &amp; Web UI (Python 3.8+)
│   ├── directdrop_pc/     # HTTP server, discovery, drive, transfers, optional Tk UI
│   ├── web/               # Split Web UI (index.html, style.css, app.js, manifest)
│   ├── tests/             # Automated test suite
│   ├── run.py
│   ├── launch-linux.sh
│   └── launch-windows.bat
├── index.html             # GitHub Pages entry (desktop-only Web UI)
├── style.css
├── app.js
├── manifest.webmanifest
├── LICENSE
└── README.md</code></pre>

<h2>Changelog</h2>

<ul>
  <li><strong>v2.1.1:</strong> Native Android APK (~346 KB), desktop-only Python server + split Web UI (<code>index.html</code>, <code>style.css</code>, <code>app.js</code>), auto desktop server detection, fullscreen mode, Receive PIN, selective file accept, and multicast/chunked-upload fixes.</li>
  <li><strong>v2.0.0:</strong> Multi-root shared folders, recursive search, HTTP 206 media streaming, streaming ZIP downloads, drag-and-drop uploads, clipboard paste, <code>curl</code> CLI, password auth, read-only mode, and IP approval.</li>
  <li><strong>v1.4.1:</strong> Live Wi-Fi device discovery, device renaming, and 1-tap connect invites.</li>
</ul>

<h2>Credits</h2>

<ul>
  <li><strong><a href="https://github.com/Cyberkillert/SpotCast">SpotCast</a> &amp; <a href="https://github.com/matan-h/Transfer">matan-h/Transfer</a>:</strong> Shared folder browsing, HTTP 206 streaming, streaming ZIP downloads, IP approval, password auth, clipboard paste, and <code>curl</code> CLI.</li>
  <li><strong><a href="https://github.com/localsend/localsend">LocalSend</a>:</strong> Inspiration for LAN discovery, selective file acceptance, Quick Save, and Receive PIN / passcode protection.</li>
</ul>

<h2>License</h2>

<p>Licensed under <a href="LICENSE">GPL-3.0</a>.</p>
