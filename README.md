<div align="center">

<h1>DirectDrop</h1>

<p>
  <strong>Fast, lightweight local network (Wi-Fi / hotspot) file sharing and media streaming between your PC and phone.</strong><br/>
  Zero cloud uploads. Zero external dependencies. 100% free.
</p>

<p>
  <a href="https://mgxarnab.github.io/DirectDrop/">
    <img src="https://img.shields.io/badge/Launch%20Web%20UI-Local%20Version%20Only-1976D2?style=for-the-badge&logo=githubpages&logoColor=white" alt="Launch Web UI (Local Version Only)" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-2E7D32?style=for-the-badge&logo=gnu&logoColor=white" alt="License: GPL-3.0" />
  </a>
  <a href="desktop/directdrop_lan.py">
    <img src="https://img.shields.io/badge/Python-3.8%2B-3776AB?style=for-the-badge&logo=python&logoColor=white" alt="Python 3.8+" />
  </a>
</p>

<p>
  <img src="https://img.shields.io/badge/Linux-FCC624?style=flat-square&logo=linux&logoColor=black" alt="Linux" />
  <img src="https://img.shields.io/badge/Windows-0078D6?style=flat-square&logo=windows&logoColor=white" alt="Windows" />
  <img src="https://img.shields.io/badge/Android%20(Termux)-3DDC84?style=flat-square&logo=android&logoColor=black" alt="Android Termux" />
  <img src="https://img.shields.io/badge/Mode-Local%20LAN%20Only-6A1B9A?style=flat-square" alt="Local LAN Only" />
</p>

</div>

<hr />

<h2>Why Local-Only? (No Internet P2P)</h2>

<p>
  Reliable peer-to-peer (P2P) file sharing across different networks (like mobile data to Wi-Fi) requires <strong>TURN relay servers</strong> to bypass strict carrier firewalls and CGNAT. Good TURN servers cost money to run and scale.
</p>

<p>
  I don't have the money to buy TURN servers right now, and I don't expect donations yet because everyone wants to use free stuff. Instead of shipping a broken internet mode or paying out of pocket, DirectDrop is kept <strong>100% free and local-only</strong> — running at full Wi-Fi/Ethernet speed on your own devices.
</p>

<h2>Features</h2>

<ul>
  <li><strong>Live Device Discovery:</strong> Devices open on the same Wi-Fi appear automatically with customizable names and 1-tap connect invites.</li>
  <li><strong>Shared Folders &amp; Media Streaming:</strong> Share multiple local directories with breadcrumb browsing, recursive search, type filters, folder QR codes, and inline video/audio/image streaming with HTTP 206 byte-range seeking.</li>
  <li><strong>On-the-Fly Streaming ZIP:</strong> Download entire folders or multi-selected files as chunked streaming ZIP archives with zero temp files.</li>
  <li><strong>Uploads, Clipboard Paste &amp; <code>curl</code> CLI:</strong> Drag-and-drop file/folder uploads, 1-tap clipboard text saving, plus direct <code>curl</code> listing, <code>PUT</code> uploads, downloads, and deletes.</li>
  <li><strong>Full LAN Speed:</strong> Direct HTTP streaming over local Wi-Fi or hotspot with no bandwidth caps or file size limits.</li>
  <li><strong>Zero Install:</strong> Single Python 3 standard-library server (<code>desktop/directdrop_lan.py</code>) and plain HTML/CSS/JS frontend.</li>
  <li><strong>Easy Pairing &amp; Security:</strong> 6-digit room code, auto-rotating QR code (every 30s), optional room passphrase, host-only IP Allow/Block controls, drive password protection, read-only mode, and optional local TLS (<code>--tls</code>).</li>
</ul>

<h2>Quick Start</h2>

<table>
  <thead>
    <tr>
      <th>Platform</th>
      <th>Command</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><strong>Linux / macOS</strong></td>
      <td><code>./desktop/launch-linux.sh</code> or <code>python3 desktop/directdrop_lan.py --share ~/Downloads</code></td>
    </tr>
    <tr>
      <td><strong>Windows</strong></td>
      <td>Double-click <code>desktop\launch-windows.bat</code> or run <code>python desktop\directdrop_lan.py --share C:\Users\You\Downloads</code></td>
    </tr>
    <tr>
      <td><strong>Android (Termux)</strong></td>
      <td><code>pkg install python &amp;&amp; python desktop/directdrop_lan.py --no-browser --share ~/storage/downloads</code></td>
    </tr>
  </tbody>
</table>

<p>
  Open the printed <code>http://&lt;your-lan-ip&gt;:8765</code> address (or scan the QR code) on any other device connected to the same Wi-Fi or hotspot.
</p>

<h2>Optional Flags</h2>

<pre><code>python3 desktop/directdrop_lan.py --port 8765 --share ~/Downloads --drive-password secret --ip-approve --tls --no-browser</code></pre>

<table>
  <thead>
    <tr>
      <th>Flag</th>
      <th>Description</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><code>--port &lt;number&gt;</code></td>
      <td>Run on a custom port (default: <code>8765</code>).</td>
    </tr>
    <tr>
      <td><code>--share &lt;dir&gt;</code></td>
      <td>Share a local directory in the LAN Files tab (can be passed multiple times).</td>
    </tr>
    <tr>
      <td><code>--drive-password &lt;pw&gt;</code></td>
      <td>Protect shared folders and <code>curl</code> CLI routes with hashed HTTP Basic Auth.</td>
    </tr>
    <tr>
      <td><code>--read-only</code></td>
      <td>Disable all uploads, folder uploads, clipboard pastes, and deletes on shared folders.</td>
    </tr>
    <tr>
      <td><code>--ip-approve</code></td>
      <td>Require host-only approval for LAN clients (Allow/Block managed from the host UI).</td>
    </tr>
    <tr>
      <td><code>--tls</code></td>
      <td>Enable local self-signed HTTPS (requires <code>openssl</code> in PATH; enables in-browser camera QR scanning).</td>
    </tr>
    <tr>
      <td><code>--no-browser</code></td>
      <td>Start the server without auto-opening a browser tab.</td>
    </tr>
  </tbody>
</table>

<h2>Changelog</h2>

<h3>v2.0.0</h3>

<ul>
  <li><strong>Multi-Root Shared Folders:</strong> Added a LAN-only <strong>Files</strong> tab (<code>js/drive.js</code>) supporting multiple shared directories via <code>--share</code> or live host-side add/remove, breadcrumb navigation, <code>ETag</code>/<code>304</code> gzipped listings, recursive search, type filters, sort cycling, folder deep-links, and offline folder QR codes.</li>
  <li><strong>Inline Media Streaming &amp; Lightbox:</strong> Added RFC 9110 <code>HTTP 206 Partial Content</code> byte-range streaming for video, audio, and images with Prev/Next navigation and keyboard controls.</li>
  <li><strong>On-the-Fly Streaming ZIP:</strong> Added chunked HTTP/1.1 streaming ZIP downloads for full folders and multi-selected items with zero temporary files.</li>
  <li><strong>Uploads, Clipboard Paste &amp; <code>curl</code> CLI:</strong> Added non-overwriting file/folder uploads, drag-and-drop support, 1-tap clipboard text paste, bulk delete, and full <code>curl</code> CLI access (<code>GET</code>, <code>PUT</code>, <code>DELETE</code>).</li>
  <li><strong>Host-Only Security Controls:</strong> Added <code>--drive-password</code> (salted HTTP Basic Auth), <code>--read-only</code> mode, and host-only <code>--ip-approve</code> Allow/Block controls, alongside canonical path isolation and anti-XSS attachment enforcement.</li>
  <li><strong>UI &amp; Stability Fixes:</strong> Cleaned up redundant status badges, fixed frame-0 header/passphrase bindings, and preserved <code>#drive=...</code> deep-links when leaving rooms.</li>
</ul>

<h3>v1.4.1</h3>

<ul>
  <li><strong>Modular CSS Architecture:</strong> Split the monolithic stylesheet into parallel-loaded <code>css/tokens.css</code>, <code>css/components.css</code>, and <code>css/layout.css</code> for cleaner styling and easier maintenance.</li>
  <li><strong>Live Wi-Fi Device Discovery:</strong> Added live device presence, instant device renaming, and 1-tap connect invites across both GitHub Pages (same-Wi-Fi P2P) and the Desktop LAN server (SSE presence hub + UDP multicast on <code>224.0.0.167:53317</code>).</li>
  <li><strong>GitHub Pages Same-Wi-Fi Fix:</strong> Resolved the <code>Server Offline</code> lockout when opening from GitHub Pages so devices on the same Wi-Fi connect directly with zero paid TURN relays.</li>
  <li><strong>Asset &amp; Cache Updates:</strong> Updated LAN server static route whitelists and bumped asset cache versions.</li>
</ul>

<h2>Credits &amp; Attribution</h2>

<p>
  Shared folder browsing, media streaming, ZIP downloads, and CLI features are forked from <a href="https://github.com/Cyberkillert/SpotCast">SpotCast</a>, which is based on the main upstream repository <a href="https://github.com/matan-h/Transfer">matan-h/Transfer</a>.
</p>

<h2>License</h2>

<p>
  Licensed under the <a href="LICENSE">GPL-3.0</a> license.
</p>