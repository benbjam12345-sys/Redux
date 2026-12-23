/* Community Mod Publisher for Kernel Launcher.
 * The native WebChromeClient file-picker callback is required by <input type=file>.
 * Public uploads activate only when CONFIG.publisherApi points at a deployed HTTPS API.
 */
(() => {
  "use strict";
  const C = window.CONFIG || {};
  const esc = s => String(s == null ? "" : s).replace(/[&<>"']/g, c => ({
    "&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"
  }[c]));
  const api = () => String(C.publisherApi || "").replace(/\/+$/, "");
  let open = false, navButton = null, topButton = null;

  const css = document.createElement("style");
  css.textContent = `
    .kl-community-top-button{display:flex;align-items:center;justify-content:center;gap:8px;height:34px;padding:0 13px;margin-left:4px;border-radius:11px;background:var(--brand-hl);color:var(--brand);box-shadow:inset 0 0 0 1px rgba(245,165,36,.3);font-size:12px;font-weight:800;white-space:nowrap;flex:none;position:relative;z-index:5}
    .kl-community-top-button:hover{background:rgba(245,165,36,.22);color:var(--c)}
    .kl-community-top-button.on{background:var(--brand);color:#16110a}
        .kl-community-wrap{max-width:1080px;margin:0 auto 36px}
    .kl-community-lead{color:var(--sec);line-height:1.65;max-width:800px;margin:8px 0 22px}
    .kl-community-grid{display:grid;grid-template-columns:minmax(0,1.2fr) minmax(280px,.8fr);gap:18px;align-items:start}
    .kl-community-box{padding:22px;border-radius:22px;background:var(--glass);box-shadow:var(--edge);min-width:0}
    .kl-community-box h2{font-size:17px;color:var(--c);margin:0 0 8px}
    .kl-community-box p{font-size:12.5px;line-height:1.55;color:var(--sec);margin:0 0 18px}
    .kl-community-form{display:grid;grid-template-columns:1fr 1fr;gap:14px}
    .kl-community-field{display:flex;flex-direction:column;gap:7px;min-width:0}
    .kl-community-field.full{grid-column:1/-1}
    .kl-community-field label{font-size:12px;font-weight:700;color:var(--sec)}
    .kl-community-field input,.kl-community-field select{height:44px;min-width:0;width:100%;padding:0 12px;border-radius:12px;border:1px solid var(--div);background:rgba(0,0,0,.25);color:var(--c)}
    .kl-community-field input[type=file]{height:auto;min-height:44px;padding:10px;font-size:12px}
    .kl-community-field option{background:#171614;color:#fff}
    .kl-community-help{font-size:11px;color:var(--sec);line-height:1.55}
    .kl-community-actions{display:flex;gap:8px;flex-wrap:wrap;margin-top:16px}
    .kl-community-notice{border:1px solid var(--div);border-radius:14px;padding:13px;margin-top:16px;font-size:12px;color:var(--sec);line-height:1.6}
    .kl-community-state{margin-top:13px;font-size:12px;line-height:1.6;overflow-wrap:anywhere}
    .kl-community-state.bad{color:var(--red)}.kl-community-state.ok{color:var(--ok)}
    .kl-community-command{display:block;white-space:pre-wrap;overflow-wrap:anywhere;background:#050505;border-radius:12px;padding:12px;color:var(--ok);font:12px/1.6 var(--mono);margin-top:12px}
    .kl-community-item{padding:13px 0;border-top:1px solid var(--div)}
    .kl-community-profile-preview{display:flex;align-items:center;gap:10px;margin-top:9px;color:var(--sec);font-size:12px}
    .kl-community-profile-preview[hidden]{display:none}
    .kl-community-profile-preview img{width:48px;height:48px;border-radius:50%;object-fit:cover;box-shadow:0 0 0 1px var(--div)}
    .kl-community-title{font-weight:700;color:var(--c)}.kl-community-meta{color:var(--sec);font-size:11px;margin-top:4px}
    @media(max-width:900px){.kl-community-grid{grid-template-columns:1fr}}
    @media(max-width:600px){.kl-community-form{grid-template-columns:1fr}.kl-community-field.full{grid-column:auto}.kl-community-box{padding:16px}}
  `;
  document.head.appendChild(css);

  function ensureNav() {
    const rail = document.getElementById("rail");
    if (rail) {
      navButton = rail.querySelector("[data-kl-community-nav]");
      if (!navButton) {
        navButton = document.createElement("button");
        navButton.className = "rb";
        navButton.type = "button";
        navButton.setAttribute("data-kl-community-nav", "1");
        navButton.title = "Publish Mods";
        navButton.setAttribute("aria-label", "Publish Mods");
        navButton.innerHTML = '<svg class="i" viewBox="0 0 24 24"><path d="M12 3v18M3 12h18"/><rect x="4" y="4" width="16" height="16" rx="3"/></svg>';
        const logo = rail.querySelector(".rlogo");
        if (logo && logo.nextSibling) rail.insertBefore(navButton, logo.nextSibling);
        else rail.appendChild(navButton);
      }
    }

    const bar = document.querySelector(".bar");
    if (bar) {
      topButton = bar.querySelector("[data-kl-community-nav].kl-community-top-button");
      if (!topButton) {
        topButton = document.createElement("button");
        topButton.className = "kl-community-top-button";
        topButton.type = "button";
        topButton.setAttribute("data-kl-community-nav", "1");
        topButton.innerHTML = '<svg class="i" viewBox="0 0 24 24"><path d="M12 3v18M3 12h18"/></svg><span>Publish Mods</span>';
        const bsp = bar.querySelector(".bsp");
        if (bsp) bar.insertBefore(topButton, bsp);
        else bar.appendChild(topButton);
      }
    }
  }

  function setNavActive(active) {
    ensureNav();
    if (navButton) navButton.classList.toggle("on", !!active);
    if (topButton) {
      topButton.classList.toggle("on", !!active);
      const label = topButton.querySelector("span");
      if (label) label.textContent = active ? "Community Mods" : "Publish Mods";
    }
  }

  function status(text, kind) {
    const n = document.getElementById("kl-pub-state");
    if (!n) return;
    n.className = "kl-community-state " + (kind || "");
    n.textContent = text;
  }

  async function loadGames() {
    try {
      const base = "https://raw.githubusercontent.com/" + encodeURIComponent(C.repo || "stripesvr/kernel-launcher").replace("%2F","/") + "/" + encodeURIComponent(C.branch || "main") + "/games.json";
      const r = await fetch(base, {cache:"no-store"});
      if (!r.ok) throw new Error("Catalog unavailable");
      const j = await r.json();
      games = Array.isArray(j.games) ? j.games : [];
    } catch (_) { games = []; }
  }

  function renderPage() {
    const page = document.getElementById("page");
    if (!page) return;
    setNavActive(true);
    page.innerHTML = `
      <div class="kl-community-wrap">
        <h1>Add Your Own Mod</h1>
        <div class="kl-community-lead">Upload a real mod ZIP. A profile image is optional, like a creator or channel avatar. The launcher derives the launch command from the ZIP containing a validated <code>run.sh</code>; there is no game selection, command-text field, or direct URL.</div>
        <div class="kl-community-grid">
          <section class="kl-community-box">
            <h2>Publish a mod</h2>
            <p>Use a ZIP that contains a real <code>run.sh</code> launcher and the files it needs.</p>
            <form id="kl-publish-form" class="kl-community-form" autocomplete="off">
              <div class="kl-community-field full">
                <label for="kl-mod-title">MOD TITLE</label>
                <input id="kl-mod-title" maxlength="64" minlength="3" pattern="[A-Za-z0-9][A-Za-z0-9 ._()+-]{1,62}[A-Za-z0-9)]" placeholder="My Mod" required>
              </div>
              <div class="kl-community-field full">
                <label for="kl-mod-zip">MOD ZIP FILE</label>
                <input id="kl-mod-zip" type="file" accept=".zip,application/zip,application/x-zip-compressed,application/octet-stream" required>
                <div class="kl-community-help" id="kl-zip-info">Choose the actual ZIP file from your headset. No direct URL or pasted command is accepted.</div>
              </div>
              <div class="kl-community-field full">
                <label for="kl-profile-image">PROFILE IMAGE (OPTIONAL)</label>
                <input id="kl-profile-image" type="file" accept="image/png,image/jpeg,image/webp">
                <div class="kl-community-help">Add a creator/channel avatar that appears with the mod listing. PNG, JPG, or WebP; up to 5 MiB. Leave empty to use a default avatar.</div>
                <div class="kl-community-profile-preview" id="kl-profile-preview" hidden><img id="kl-profile-preview-img" alt="Profile image preview"><span id="kl-profile-preview-label">Profile image selected</span></div>
              </div>
              <div class="kl-community-field full">
                <label>GENERATED COMMAND PREVIEW</label>
                <output class="kl-community-command" id="kl-generated-command">The command is generated after the server validates your ZIP.</output>
              </div>
              <div class="kl-community-field full">
                <div class="kl-community-actions">
                  <button class="b brand lg" id="kl-publish" type="submit">Publish Mod</button>
                  <button class="b" id="kl-clear" type="reset">Clear</button>
                </div>
              </div>
            </form>
            <div id="kl-pub-state" class="kl-community-state"></div>
            <div class="kl-community-notice"><b>Upload checks</b><br>Duplicate detection, rate limits, ZIP path validation, shell syntax checks, and review before public listing. Uploaded scripts are inspected but never executed on the catalog server.</div>
          </section>
          <section class="kl-community-box">
            <h2>Community mods</h2>
            <p>Approved uploads and their optional creator profiles appear here once the shared HTTPS catalog is online.</p>
            <div id="kl-community-list"><div class="kl-community-item">Loading public catalog…</div></div>
            <div class="kl-community-help" id="kl-catalog-state"></div>
          </section>
        </div>
            <div id="kl-pub-state" class="kl-community-state"></div>
            <div class="kl-community-notice"><b>Upload checks</b><br>Duplicate detection, upload rate limits, ZIP path validation, shell syntax checks, and review before public listing. Uploaded scripts are inspected but never executed on the catalog server.</div>
          </section>
          <section class="kl-community-box">
            <h2>Community mods</h2>
            <p>Approved submissions appear here for all launcher users after the shared HTTPS catalog is deployed and configured.</p>
            <div id="kl-community-list"><div class="kl-community-item">Loading public catalog…</div></div>
            <div class="kl-community-help" id="kl-catalog-state"></div>
          </section>
        </div>
      </div>`;

    const file = document.getElementById("kl-mod-zip");
    file.addEventListener("change", async () => {
      const f = file.files && file.files[0];
      const inf = document.getElementById("kl-zip-info");
      const out = document.getElementById("kl-generated-command");
      if (!f) { inf.textContent = "Choose the actual ZIP file from your headset."; return; }
      inf.textContent = f.name + " · " + (f.size / 1048576).toFixed(2) + " MiB";
      out.textContent = "The command is generated after server validation.";
      if (!/\.zip$/i.test(f.name) || f.size < 22) { status("Choose a complete .zip file.", "bad"); return; }
      try {
        const sig = new Uint8Array(await f.slice(0,4).arrayBuffer());
        if (sig[0] !== 0x50 || sig[1] !== 0x4b) status("This file does not have a ZIP signature.", "bad");
        else status("ZIP selected. Ready to submit.", "ok");
      } catch (_) { status("ZIP selected; full validation happens on the server.", "ok"); }
    });

    const profileInput = document.getElementById("kl-profile-image");
    profileInput.addEventListener("change", () => {
      const f = profileInput.files && profileInput.files[0];
      const wrap = document.getElementById("kl-profile-preview");
      const img = document.getElementById("kl-profile-preview-img");
      const label = document.getElementById("kl-profile-preview-label");
      if (!f) { wrap.hidden = true; img.removeAttribute("src"); return; }
      if (!["image/png", "image/jpeg", "image/webp"].includes(f.type) || f.size > 5 * 1024 * 1024) {
        profileInput.value = ""; wrap.hidden = true; img.removeAttribute("src");
        status("Profile image must be PNG, JPG, or WebP and no larger than 5 MiB.", "bad"); return;
      }
      img.src = URL.createObjectURL(f); label.textContent = f.name; wrap.hidden = false;
      status("Optional profile image selected.", "ok");
    });
    document.getElementById("kl-publish-form").addEventListener("submit", async e => {
      e.preventDefault();
      await publish();
    });
    document.getElementById("kl-clear").addEventListener("click", () => setTimeout(() => {
      const o = document.getElementById("kl-generated-command");
      if (o) o.textContent = "Waiting for the server to inspect an uploaded ZIP.";
      status("", "");
    }, 0));
    loadPublicMods();
  }

  async function publish() {
    const title = (document.getElementById("kl-mod-title").value || "").trim();
    const file = document.getElementById("kl-mod-zip").files?.[0];
    const profile = document.getElementById("kl-profile-image").files?.[0] || null;
    if (!/^[A-Za-z0-9][A-Za-z0-9 ._()+-]{1,62}[A-Za-z0-9)]$/.test(title) || title.length < 3 || title.length > 64) {
      status("Use a clear 3–64 character mod title. Arbitrary command text is not accepted.", "bad"); return;
    }
    if (!file || !/\.zip$/i.test(file.name) || file.size < 22) { status("Select the actual ZIP file first.", "bad"); return; }
    if (profile && (!["image/png", "image/jpeg", "image/webp"].includes(profile.type) || profile.size > 5 * 1024 * 1024)) {
      status("Profile image must be PNG, JPG, or WebP and no larger than 5 MiB.", "bad"); return;
    }
    const endpoint = api();
    if (!endpoint) {
      status("The public catalog server is not reachable yet. Try again after the shared catalog is deployed.", "bad"); return;
    }
    const last = Number(localStorage.getItem("kl-last-publish") || "0");
    if (Date.now() - last < 30000) { status("Please wait 30 seconds between submission attempts.", "bad"); return; }
    const btn = document.getElementById("kl-publish");
    btn.disabled = true; btn.textContent = "Uploading ZIP…";
    localStorage.setItem("kl-last-publish", String(Date.now()));
    try {
      const form = new FormData();
      form.append("title", title);
      // Hidden generic catalog identity: users do not have to select a game.
      form.append("game_id", "community");
      form.append("game_name", "Community Mods");
      form.append("zip", file, file.name);
      if (profile) form.append("profile", profile, profile.name);
      const r = await fetch(endpoint + "/api/mods", {method:"POST", body:form});
      const data = await r.json().catch(() => ({}));
      if (!r.ok && r.status !== 202) throw new Error(data.detail || ("Upload failed (HTTP " + r.status + ")"));
      document.getElementById("kl-generated-command").textContent = data.generated_command || "Command generated; review the submission before installing.";
      status(data.message || "ZIP uploaded and queued for review.", "ok");
      document.getElementById("kl-publish-form").reset();
      document.getElementById("kl-zip-info").textContent = "Choose the actual ZIP file from your headset.";
      document.getElementById("kl-profile-preview").hidden = true;
      document.getElementById("kl-profile-preview-img").removeAttribute("src");
      await loadPublicMods();
    } catch (err) { status(String(err.message || err), "bad"); }
    finally { btn.disabled = false; btn.textContent = "Publish Mod"; }
  }
  async function loadPublicMods() {
    const list = document.getElementById("kl-community-list");
    const state = document.getElementById("kl-catalog-state");
    if (!list || !state) return;
    const endpoint = api();
    if (!endpoint) {
      list.innerHTML = '<div class="kl-community-item">No live catalog configured.</div>';
      state.textContent = "A shared HTTPS server is required before users can share uploads publicly.";
      return;
    }
    try {
      const r = await fetch(endpoint + "/api/mods?limit=100", {cache:"no-store"});
      if (!r.ok) throw new Error("HTTP " + r.status);
      const body = await r.json();
      const mods = Array.isArray(body.mods) ? body.mods : [];
      list.innerHTML = mods.length ? mods.map(m => {
        const rawAvatar = typeof m.profile_image_url === "string" ? m.profile_image_url : "";\n        const avatarUrl = rawAvatar.startsWith("/") ? endpoint + rawAvatar : (/^https:\/\//i.test(rawAvatar) ? rawAvatar : "");
        const avatar = avatarUrl ? '<img src="' + esc(avatarUrl) + '" alt="" style="width:34px;height:34px;object-fit:cover;border-radius:50%;vertical-align:middle;margin-right:9px">'
          : '<span style="display:inline-grid;place-items:center;width:34px;height:34px;border-radius:50%;background:var(--brand-hl);color:var(--brand);font-weight:800;vertical-align:middle;margin-right:9px">' + esc((m.title || "M").slice(0,1).toUpperCase()) + '</span>';
        return '<article class="kl-community-item"><div class="kl-community-title">' + avatar + esc(m.title) + '</div><div class="kl-community-meta">' + esc(m.profile_name || "Community creator") + ' · ' + esc(m.zip_name || "mod.zip") + ' · ' + (Number(m.zip_size || 0) / 1048576).toFixed(2) + ' MiB</div><div class="kl-community-actions"><button class="b" data-kl-download="' + esc(m.id) + '">Download ZIP</button></div></article>';
      }).join("") : '<div class="kl-community-item">No approved mods yet.</div>';
      list.querySelectorAll("[data-kl-download]").forEach(b => b.addEventListener("click", () => {
        const a = document.createElement("a");
        a.href = endpoint + "/api/mods/" + encodeURIComponent(b.dataset.klDownload) + "/download";
        a.download = ""; a.target = "_blank"; a.rel = "noopener"; document.body.appendChild(a); a.click(); a.remove();
      }));
      state.textContent = "Public catalog connected.";
    } catch (e) { list.innerHTML = '<div class="kl-community-item">Catalog unavailable.</div>'; state.textContent = String(e.message || e); }
  }
  document.addEventListener("click", e => {
    const b = e.target.closest("[data-kl-community-nav]");
    if (b) {
      e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
      open = true;
      ensureNav(); setNavActive(true); renderPage();
      return;
    }
    if (open && e.target.closest("[data-go],[data-game],[data-play],[data-tab],[data-ver]")) {
      open = false;
      setNavActive(false);
    }
  }, true);

  const mo = new MutationObserver(() => ensureNav());
  function begin() {
    const rail = document.getElementById("rail");
    if (rail) { ensureNav(); mo.observe(rail, {childList:true}); }
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", begin, {once:true});
  else begin();
})();
