<div align="center">

<h1>DirectDrop</h1>

<p>
  <strong>Fast, ultra-lightweight local network (Wi-Fi / hotspot) file sharing and media streaming between Android, Linux, Windows, and any browser.</strong><br/>
  Zero cloud uploads. Zero external dependencies. Free and open source.
</p>

<p>
  <a href="https://github.com/MGXARNAB/DirectDrop/releases/latest">
    <img src="https://img.shields.io/badge/Release-v2.1.1-3DDC84?style=for-the-badge&logo=github&logoColor=black" alt="Release v2.1.1" />
  </a>
  <a href="https://mgxarnab.github.io/DirectDrop/">
    <img src="https://img.shields.io/badge/Launch%20Web%20UI-Fullscreen%20Hub-1976D2?style=for-the-badge&logo=githubpages&logoColor=white" alt="Launch Web UI Fullscreen Hub" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-2E7D32?style=for-the-badge&logo=gnu&logoColor=white" alt="License: GPL-3.0" />
  </a>
  <a href="desktop/run.py">
    <img src="https://img.shields.io/badge/Python-3.8%2B-3776AB?style=for-the-badge&logo=python&logoColor=white" alt="Python 3.8+" />
  </a>
</p>

<p>
  <img src="https://img.shields.io/badge/Android-Native%20App%20(~346%20KB)-3DDC84?style=flat-square&logo=android&logoColor=black" alt="Android Native App" />
  <img src="https://img.shields.io/badge/Linux-Web%20UI%20%2B%20Python%20Server-FCC624?style=flat-square&logo=linux&logoColor=black" alt="Linux Web UI and Python Server" />
  <img src="https://img.shields.io/badge/Windows-Web%20UI%20%2B%20Python%20Server-0078D6?style=flat-square&logo=windows&logoColor=white" alt="Windows Web UI and Python Server" />
  <img src="https://img.shields.io/badge/Mode-Local%20LAN%20Only-6A1B9A?style=flat-square" alt="Local LAN Only" />
</p>

</div>

<hr />

<h2>Platforms &amp; Cross-Platform Connect</h2>

<ul>
  <li><strong>Android App (v2.1.1 — Launched):</strong> Native Android app written in pure Java + Android SDK with no external runtime dependencies (~346 KB signed release APK), Material 3 Expressive UI, and dynamic theming.</li>
  <li><strong>PC Web UI &amp; Local Server (v2.1.1 — Launched):</strong> A lightweight Python 3.8+ standard-library LAN server paired with the <strong>fullscreen Web UI</strong> (not a compiled native desktop app), plus an optional Tkinter control window for managing shared folders and transfers. Works on Linux, Windows, and macOS with no <code>pip install</code> required.</li>
  <li><strong>Fullscreen Web UI &amp; GitHub Pages Hub:</strong> Built-in edge-to-edge <strong>Fullscreen Mode</strong> (no browser edges via <code>⛶ Fullscreen</code> / <code>F11</code>) that works on your local LAN server and on <a href="https://mgxarnab.github.io/DirectDrop/">GitHub Pages</a> as an installable fullscreen PWA.</li>
  <li><strong>Cross-Connect:</strong> The Android app, PC Web UI / local server, and <code>curl</code> CLI all speak the same local network protocol—discover devices over Wi-Fi/hotspot and transfer files, text, or stream media across devices.</li>
</ul>

<h2>How to Run (Easy Guide)</h2>

<h3>1. Android (Native App)</h3>

<ol>
  <li>Download <code>DirectDrop-v2.1.1.apk</code> from <a href="https://github.com/MGXARNAB/DirectDrop/releases/latest">GitHub Releases</a>.</li>
  <li>Tap the APK to install (if you have an older debug build installed, uninstall it first).</li>
  <li>Open DirectDrop while connected to Wi-Fi or a mobile hotspot—your phone goes <strong>Live on Wi-Fi</strong>.</li>
</ol>

<h3>2. Linux / macOS (PC Web UI + Local Server)</h3>

<p>Make sure Python 3.8+ is installed, then clone or download the repository:</p>

<pre><code>git clone https://github.com/MGXARNAB/DirectDrop.git
cd DirectDrop
chmod +x desktop/launch-linux.sh
./desktop/launch-linux.sh --web-app</code></pre>

<p><em>This starts the local server and opens the fullscreen Web UI in a chromeless browser window. Omit <code>--web-app</code> to open the optional Python/Tkinter control window instead (on Debian / Ubuntu / Linux Mint, install <code>sudo apt install python3-tk</code> if Tkinter is missing).</em></p>

<h3>3. Windows 10 / 11 (PC Web UI + Local Server)</h3>

<ol>
  <li>Install <a href="https://www.python.org/downloads/">Python 3.8+</a> (check <strong>Add Python to PATH</strong> during setup).</li>
  <li>Download and extract the repo (or <code>DirectDrop-PC-v2.1.1.zip</code> from Releases).</li>
  <li>Run <code>python desktop\run.py --web-app</code> in Command Prompt / PowerShell for the fullscreen Web UI (or double-click <code>desktop\launch-windows.bat</code> for the Tkinter control window).</li>
</ol>

<h3>4. All PC Modes</h3>

<table>
  <thead>
    <tr>
      <th>Mode</th>
      <th>Command</th>
      <th>What It Does</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><strong>Fullscreen Web UI</strong></td>
      <td><code>python3 desktop/run.py --web-app</code></td>
      <td>Starts the local server and opens the Web UI in a zero-edge fullscreen browser app window.</td>
    </tr>
    <tr>
      <td><strong>Headless LAN Server</strong></td>
      <td><code>python3 desktop/run.py --headless --share ~/Downloads</code></td>
      <td>Runs discovery + file sharing in the terminal with no window; open <code>http://&lt;lan-ip&gt;:8765</code> in any browser (also works in <strong>Android Termux</strong>).</td>
    </tr>
    <tr>
      <td><strong>Tkinter Control Window</strong></td>
      <td><code>python3 desktop/run.py</code> <em>(or add <code>--fullscreen</code>)</em></td>
      <td>Opens the optional Python/Tkinter window for managing transfers, shared folders, and QR codes (<code>F11</code> toggles fullscreen, <code>Esc</code> exits).</td>
    </tr>
    <tr>
      <td><strong>GitHub Pages Hub</strong></td>
      <td>Open <a href="https://mgxarnab.github.io/DirectDrop/">mgxarnab.github.io/DirectDrop</a></td>
      <td>Enter your PC/phone LAN address (<code>http://&lt;lan-ip&gt;:8765</code>) and hit <code>⛶ Fullscreen</code> for an app-like view.</td>
    </tr>
  </tbody>
</table>

<p>
  <strong>Connecting from another device:</strong> Keep both devices on the same Wi-Fi or hotspot. Open the printed <code>http://&lt;your-lan-ip&gt;:8765</code> address in any browser, or let the Android app and PC server discover each other over LAN (with <strong>Scan Subnet</strong> / <strong>QR Code</strong> as fallbacks).
</p>

<h2>Optional CLI Flags (<code>desktop/run.py</code>)</h2>

<pre><code>python3 desktop/run.py --web-app --port 8765 --share ~/Downloads --drive-password secret --pin 2468 --ip-approve</code></pre>

<table>
  <thead>
    <tr>
      <th>Flag</th>
      <th>Description</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><code>--web-app</code></td>
      <td>Start the server and open the Web UI in a chromeless fullscreen browser window.</td>
    </tr>
    <tr>
      <td><code>--headless</code></td>
      <td>Run the server and LAN discovery in the terminal without opening any window.</td>
    </tr>
    <tr>
      <td><code>--fullscreen</code></td>
      <td>Open the optional Tkinter control window directly in edge-to-edge fullscreen mode.</td>
    </tr>
    <tr>
      <td><code>--port &lt;number&gt;</code></td>
      <td>Run the HTTP server on a custom port (default: <code>8765</code>).</td>
    </tr>
    <tr>
      <td><code>--share &lt;dir&gt;</code></td>
      <td>Share a local directory in Shared Folders (can be passed multiple times).</td>
    </tr>
    <tr>
      <td><code>--drive-password &lt;pw&gt;</code></td>
      <td>Protect shared folders and <code>curl</code> CLI routes with a password.</td>
    </tr>
    <tr>
      <td><code>--pin &lt;code&gt;</code></td>
      <td>Require a Receive PIN / passcode before accepting incoming transfers.</td>
    </tr>
    <tr>
      <td><code>--read-only</code></td>
      <td>Disable uploads, clipboard pastes, and deletes on shared folders.</td>
    </tr>
    <tr>
      <td><code>--ip-approve</code></td>
      <td>Require host-side approval for LAN browser clients (Allow / Block shield).</td>
    </tr>
  </tbody>
</table>

<h2>Features</h2>

<ul>
  <li><strong>Ultra-Lightweight &amp; Zero Bloat:</strong> Pure Java + Android SDK (~346 KB APK) on mobile, a Python 3.8+ standard-library local server on PC, and a single-file fullscreen Web UI—no cloud accounts, no telemetry, and no required third-party packages.</li>
  <li><strong>Multi-Strategy LAN Discovery:</strong> Dual UDP broadcast (<code>41876</code>) + multicast (<code>224.0.0.167:53317</code>) paired with a fast <code>/24</code> HTTP subnet scanner fallback for routers and hotspots that block multicast.</li>
  <li><strong>Local Security &amp; Access Controls:</strong> Receive PIN / passcode protection (inspired by LocalSend), manual Accept/Decline prompts with selective file acceptance, Quick Save (<code>off</code> / <code>trusted</code> / <code>all</code>), QR code pairing, shared folder password protection, read-only mode, and host-only IP Allow/Block controls. <em>(DirectDrop is built for trusted local Wi-Fi networks and personal hotspots rather than untrusted public networks.)</em></li>
  <li><strong>Shared Folders &amp; DirectStream:</strong> Share multiple local folders with recursive search, inline video/audio/image playback via RFC 9110 <code>HTTP 206 Partial Content</code> byte-range seeking, and a fullscreen media lightbox.</li>
  <li><strong>On-the-Fly Streaming ZIP, Uploads &amp; <code>curl</code> CLI:</strong> Download entire folders as chunked streaming ZIP archives with no temp files, drag-and-drop uploads, 1-tap clipboard text saving, and direct <code>curl</code> <code>GET</code> / <code>PUT</code> / <code>DELETE</code> support.</li>
  <li><strong>Material 3 Expressive Design:</strong> Matching Light &amp; Dark M3 palettes across Android, Web UI, and the Tkinter control window, including the 7-shape morphing <strong>Live on Wi-Fi</strong> status indicator.</li>
</ul>

<h2>Why Local-Only? (No Internet P2P)</h2>

<p>
  Reliable peer-to-peer (P2P) file sharing across different networks (like mobile data to Wi-Fi) requires <strong>TURN relay servers</strong> to bypass strict carrier firewalls and CGNAT. Good TURN servers cost money to run and scale.
</p>

<p>
  I don't have the money to buy TURN servers right now, and I don't expect donations yet because everyone wants to use free stuff. Instead of shipping a broken internet mode or paying out of pocket, DirectDrop is kept <strong>free, lightweight, and local-only</strong> — running at local Wi-Fi/Ethernet speed on your own devices.
</p>

<h2>Repository Structure</h2>

<pre><code>DirectDrop/
├── android/               # Native Android app source (Java / Android SDK)
├── desktop/               # PC Web UI &amp; local LAN server (Python 3.8+)
│   ├── directdrop_pc/     # HTTP server, discovery, shared folders, transfer protocol, optional Tkinter UI
│   ├── web/               # Embedded fullscreen Web UI served locally
│   ├── tests/             # Automated cross-connect tests
│   ├── run.py             # Main PC launcher
│   ├── launch-linux.sh    # Linux / macOS quick launcher
│   └── launch-windows.bat # Windows quick launcher
├── index.html             # Fullscreen Web UI (GitHub Pages root)
├── manifest.webmanifest   # Fullscreen PWA manifest
├── LICENSE                # GPL-3.0 License
└── README.md</code></pre>

<h2>Changelog</h2>

<h3>v2.1.1 (Android App + PC Web UI Cross-Connect)</h3>

<ul>
  <li><strong>Native Android App Released:</strong> Standalone ~346 KB signed APK built in pure Java + Android SDK with M3 Expressive UI, 1300ms morphing <strong>Live on Wi-Fi</strong> status indicator, direct transfers, shared folders, and DirectStream.</li>
  <li><strong>PC Web UI &amp; Python Server Updated:</strong> Zero-dependency Python 3.8+ local server with fullscreen Web UI, optional Tkinter control window, Windows/Linux multicast fixes, smart LAN IP detection, high-DPI scaling, and chunked Android upload streaming.</li>
  <li><strong>Inbuilt Fullscreen Mode &amp; GitHub Pages Support:</strong> Added edge-to-edge fullscreen mode (<code>⛶ Fullscreen</code> / <code>F11</code> / <code>--web-app</code> / <code>--fullscreen</code>) and PWA fullscreen manifest across the local Web UI and GitHub Pages.</li>
</ul>

<h3>v2.0.0</h3>

<ul>
  <li><strong>Multi-Root Shared Folders:</strong> Added LAN Files browsing across multiple roots with recursive search, type filters, breadcrumb navigation, and folder QR codes.</li>
  <li><strong>Inline Media Streaming &amp; Streaming ZIP:</strong> Added RFC 9110 <code>HTTP 206 Partial Content</code> byte-range media streaming and chunked streaming ZIP downloads with no temp files.</li>
  <li><strong>Uploads, Clipboard Paste &amp; Security Controls:</strong> Added drag-and-drop uploads, 1-tap clipboard saving, <code>curl</code> CLI support, drive password auth, read-only mode, and IP approval.</li>
</ul>

<h3>v1.4.1</h3>

<ul>
  <li><strong>Live Wi-Fi Device Discovery:</strong> Added live device presence, instant device renaming, and 1-tap connect invites across GitHub Pages and the local LAN server.</li>
  <li><strong>Modular Web Architecture:</strong> Cleaned up styling and resolved same-Wi-Fi connection issues.</li>
</ul>

<h2>Open-Source Credits &amp; Attribution</h2>

<ul>
  <li><strong><a href="https://github.com/Cyberkillert/SpotCast">SpotCast</a> &amp; <a href="https://github.com/matan-h/Transfer">matan-h/Transfer</a>:</strong> Shared folder browsing, inline media streaming, on-the-fly ZIP downloads, and CLI features are forked/adapted from SpotCast, which is based on the upstream Transfer project.</li>
  <li><strong><a href="https://github.com/localsend/localsend">LocalSend</a>:</strong> Inspiration for local-network device discovery, selective file acceptance, the Receive PIN / passcode protection feature, and cross-platform LAN transfer workflows.</li>
  <li><strong><a href="https://m3.material.io/">Material 3 Expressive</a>:</strong> Visual language, color system, and morphing motion guidelines used across the Android and Web interfaces.</li>
  <li><strong><a href="https://shields.io/">Shields.io</a>:</strong> Status and release badges used in this documentation.</li>
</ul>

<h2>License</h2>

<p>
  Licensed under the <a href="LICENSE">GPL-3.0</a> license. Free to use, inspect, modify, and share under the same open-source terms.
</p>
