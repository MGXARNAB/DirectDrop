<div align="center">

<h1>DirectDrop</h1>

<p>
  <strong>Fast, lightweight local network (Wi-Fi / hotspot) file sharing between your PC and phone.</strong><br/>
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

<blockquote>
  <strong>Local Version Only:</strong> DirectDrop works on the <strong>same local network</strong> (Wi-Fi or mobile hotspot) using the included Python LAN server (<code>desktop/directdrop_lan.py</code>). The GitHub Pages link above only launches the web UI — you still need the local server running on your network to transfer files.
</blockquote>

<h2>Why Local-Only? (No Internet P2P)</h2>

<p>
  Reliable peer-to-peer (P2P) file sharing across different networks (like mobile data to Wi-Fi) requires <strong>TURN relay servers</strong> to bypass strict carrier firewalls and CGNAT. Good TURN servers cost money to run and scale.
</p>

<p>
  I don't have the money to buy TURN servers right now, and I don't expect donations yet because everyone wants to use free stuff. Instead of shipping a broken internet mode or paying out of pocket, DirectDrop is kept <strong>100% free and local-only</strong> — running at full Wi-Fi/Ethernet speed on your own devices.
</p>

<h2>Features</h2>

<ul>
  <li><strong>Full LAN Speed:</strong> Direct HTTP streaming over local Wi-Fi or hotspot with no bandwidth caps or file size limits.</li>
  <li><strong>Zero Install:</strong> Single Python 3 standard-library server (<code>desktop/directdrop_lan.py</code>) and plain HTML/CSS/JS frontend.</li>
  <li><strong>Easy Pairing:</strong> 6-digit room code, auto-rotating QR code (every 30s), and 1-tap nearby Wi-Fi room discovery.</li>
  <li><strong>Optional Security:</strong> Room passphrase protection, device trust list, and optional local TLS (<code>--tls</code>).</li>
  <li><strong>Auto-Pause:</strong> Idle rooms automatically pause after 1 minute with no connected devices.</li>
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
      <td><code>./desktop/launch-linux.sh</code> or <code>python3 desktop/directdrop_lan.py</code></td>
    </tr>
    <tr>
      <td><strong>Windows</strong></td>
      <td>Double-click <code>desktop\launch-windows.bat</code> or run <code>python desktop\directdrop_lan.py</code></td>
    </tr>
    <tr>
      <td><strong>Android (Termux)</strong></td>
      <td><code>pkg install python &amp;&amp; python desktop/directdrop_lan.py --no-browser</code></td>
    </tr>
  </tbody>
</table>

<p>
  Open the printed <code>http://&lt;your-lan-ip&gt;:8765</code> address (or scan the QR code) on any other device connected to the same Wi-Fi or hotspot.
</p>

<h2>Optional Flags</h2>

<pre><code>python3 desktop/directdrop_lan.py --port 8765 --tls --no-browser</code></pre>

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
      <td><code>--tls</code></td>
      <td>Enable local self-signed HTTPS (requires <code>openssl</code> in PATH; enables in-browser camera QR scanning).</td>
    </tr>
    <tr>
      <td><code>--no-browser</code></td>
      <td>Start the server without auto-opening a browser tab.</td>
    </tr>
  </tbody>
</table>

<h2>License</h2>

<p>
  Licensed under the <a href="LICENSE">GPL-3.0</a> license.
</p>