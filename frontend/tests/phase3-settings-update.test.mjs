import test from "node:test";
import assert from "node:assert/strict";

import {
  DEFAULT_MIN_MATCH_SCORE,
  MIN_MATCH_SCORE_MAX,
  MIN_MATCH_SCORE_MIN,
  buildMetadataSourcesSummary,
  describeMinMatchScore,
  inferToastTone,
  partitionMetadataSources,
  pickBuiltinMetadataSourceIds,
  pickBuiltinRecommendedMetadataSourceIds,
  pickRecommendedMetadataSourceIds,
  sanitizeMinMatchScore,
} from "../src/library-utils.ts";
import {
  DOCKER_SOCK_COMPOSE_LINE,
  DOCKER_SOCK_RUN_FLAG,
  formatGitHubTokenStatus,
  formatSelfUpdateState,
  getSelfUpdateActionMode,
} from "../src/update-utils.ts";
import {
  ApiError,
  applySystemUpdate,
  checkSystemHealth,
  fetchSystemHealth,
  fetchSystemUpdateStatus,
  isDowntimeStatusError,
  isServerRestartRecovered,
  saveSystemUpdateSettings,
} from "../src/api.ts";

test("sanitizeMinMatchScore clamps to 50..100 and falls back cleanly", () => {
  assert.equal(MIN_MATCH_SCORE_MIN, 50);
  assert.equal(MIN_MATCH_SCORE_MAX, 100);
  assert.equal(DEFAULT_MIN_MATCH_SCORE, 85);

  assert.equal(sanitizeMinMatchScore(88), 88);
  assert.equal(sanitizeMinMatchScore("76.4"), 76);
  assert.equal(sanitizeMinMatchScore(10), 50);
  assert.equal(sanitizeMinMatchScore(140), 100);
  assert.equal(sanitizeMinMatchScore(undefined), 85);
  assert.equal(sanitizeMinMatchScore(null), 85);
  assert.equal(sanitizeMinMatchScore(true), 85);
  assert.equal(sanitizeMinMatchScore(""), 85);
  assert.equal(sanitizeMinMatchScore(NaN, 78), 78);
});

test("describeMinMatchScore returns strict / balanced / loose guidance", () => {
  assert.match(describeMinMatchScore(92), /严格/);
  assert.match(describeMinMatchScore(85), /严格/);
  assert.match(describeMinMatchScore(78), /均衡/);
  assert.match(describeMinMatchScore(75), /均衡/);
  assert.match(describeMinMatchScore(60), /宽松/);
});

test("metadata source selection, partitioning, and summary helpers work for builtin and plugin sources", () => {
  const sources = [
    {
      id: "itunes",
      label: "iTunes",
      builtin: true,
      recommended: true,
      recommend_reason: "封面与曲目准确",
      fields: ["title", "artist", "cover"],
    },
    {
      id: "musicbrainz",
      label: "MusicBrainz",
      builtin: true,
      recommended: false,
      fields: ["artist", "album"],
    },
    {
      id: "discogs",
      label: "Discogs",
      builtin: true,
      recommended: false,
      fields: ["album"],
    },
    {
      id: "custom_lrc",
      label: "Custom LRC Plugin",
      builtin: false,
      recommended: true,
      recommend_reason: "高覆盖中文歌词",
      fields: ["lyrics"],
    },
  ];

  assert.deepEqual(pickRecommendedMetadataSourceIds(sources), [
    "custom_lrc",
    "itunes",
  ]);
  assert.deepEqual(pickBuiltinRecommendedMetadataSourceIds(sources), [
    "itunes",
  ]);
  assert.deepEqual(
    pickRecommendedMetadataSourceIds([
      { id: "itunes", label: "iTunes" },
      { id: "musicbrainz", label: "MusicBrainz" },
      { id: "discogs", label: "Discogs" },
      { id: "lrclib", label: "LRCLIB" },
    ]),
    ["itunes", "musicbrainz", "lrclib"],
  );
  assert.deepEqual(pickBuiltinMetadataSourceIds(sources), [
    "itunes",
    "musicbrainz",
    "discogs",
  ]);

  const allGroups = partitionMetadataSources(sources);
  assert.equal(allGroups.builtin.length, 3);
  assert.equal(allGroups.plugins.length, 1);

  const filtered = partitionMetadataSources(sources, "中文歌词");
  assert.equal(filtered.builtin.length, 0);
  assert.deepEqual(
    filtered.plugins.map((item) => item.id),
    ["custom_lrc"],
  );

  const summary = buildMetadataSourcesSummary(
    ["itunes", "custom_lrc"],
    sources,
  );
  assert.match(summary, /已选 2 \/ 4 个/);
  assert.match(summary, /iTunes/);
  assert.match(summary, /Custom LRC Plugin/);

  const emptySummary = buildMetadataSourcesSummary([], sources);
  assert.match(emptySummary, /已选 0 \/ 4 个/);
  assert.match(emptySummary, /未选择/);
});

test("pickRecommendedMetadataSourceIds prioritizes up to 3 plugins and skips musicbrainz when title+album are covered", () => {
  const catalogWithStructuredPlugins = [
    {
      id: "itunes",
      label: "iTunes",
      builtin: true,
      recommended: true,
      fields: ["title", "artist", "album", "cover"],
    },
    {
      id: "musicbrainz",
      label: "MusicBrainz",
      builtin: true,
      recommended: true,
      fields: ["title", "artist", "album"],
    },
    {
      id: "lrclib",
      label: "LRCLIB",
      builtin: true,
      recommended: true,
      fields: ["lyrics"],
    },
    {
      id: "plugin_full_1",
      label: "Full Plugin 1",
      builtin: false,
      recommended: true,
      fields: ["title", "artist", "album", "cover", "lyrics"],
    },
    {
      id: "plugin_full_2",
      label: "Full Plugin 2",
      builtin: false,
      recommended: true,
      fields: ["title", "album", "lyrics"],
    },
    {
      id: "plugin_full_3",
      label: "Full Plugin 3",
      builtin: false,
      recommended: true,
      fields: ["title", "album"],
    },
    {
      id: "plugin_full_4",
      label: "Full Plugin 4",
      builtin: false,
      recommended: true,
      fields: ["title", "album", "lyrics"],
    },
    {
      id: "plugin_optional",
      label: "Optional Plugin",
      builtin: false,
      recommended: false,
      fields: ["lyrics"],
    },
  ];

  assert.deepEqual(
    pickRecommendedMetadataSourceIds(catalogWithStructuredPlugins),
    ["plugin_full_1", "plugin_full_2", "plugin_full_3", "itunes", "lrclib"],
  );
  assert.deepEqual(
    pickRecommendedMetadataSourceIds(catalogWithStructuredPlugins, 2),
    ["plugin_full_1", "plugin_full_2", "itunes", "lrclib"],
  );
  assert.deepEqual(
    pickBuiltinRecommendedMetadataSourceIds(catalogWithStructuredPlugins),
    ["itunes", "musicbrainz", "lrclib"],
  );

  const lyricsOnlyPluginCatalog = [
    {
      id: "itunes",
      label: "iTunes",
      builtin: true,
      recommended: true,
      fields: ["title", "artist"],
    },
    {
      id: "musicbrainz",
      label: "MusicBrainz",
      builtin: true,
      recommended: true,
      fields: ["title", "album"],
    },
    {
      id: "lrclib",
      label: "LRCLIB",
      builtin: true,
      recommended: true,
      fields: ["lyrics"],
    },
    {
      id: "custom_lrc",
      label: "Custom LRC Plugin",
      builtin: false,
      recommended: true,
      fields: ["lyrics"],
    },
  ];
  assert.deepEqual(pickRecommendedMetadataSourceIds(lyricsOnlyPluginCatalog), [
    "custom_lrc",
    "itunes",
    "musicbrainz",
    "lrclib",
  ]);

  assert.deepEqual(
    pickBuiltinRecommendedMetadataSourceIds([
      { id: "lrclib", label: "LRCLIB", builtin: true },
      { id: "itunes", label: "iTunes", builtin: true },
      {
        id: "plugin_full_1",
        label: "Full Plugin 1",
        builtin: false,
        recommended: true,
      },
    ]),
    ["itunes", "lrclib"],
  );
  assert.deepEqual(pickBuiltinRecommendedMetadataSourceIds(undefined), [
    "itunes",
    "musicbrainz",
    "lrclib",
  ]);
  assert.deepEqual(pickRecommendedMetadataSourceIds(undefined), [
    "itunes",
    "musicbrainz",
    "lrclib",
  ]);
});

test("inferToastTone classifies error, warning, success, and info including composite notices", () => {
  assert.equal(inferToastTone("部分文件删除失败：demo.flac"), "error");
  assert.equal(inferToastTone("搜索连接已断开，请重新搜索"), "error");
  assert.equal(inferToastTone("请求超时，请稍后重试"), "error");
  assert.equal(inferToastTone("凭证无效或已过期"), "error");
  assert.equal(inferToastTone("无法播放该曲目"), "error");
  assert.equal(inferToastTone("处理出现异常，请重试"), "error");
  assert.equal(inferToastTone("接口返回错误"), "error");

  assert.equal(
    inferToastTone(
      "已刷新音乐库：共扫描 10 首，新增/更新 0 首，移除 0 条失效记录（异常目录：/mnt/offline）",
    ),
    "warning",
  );
  assert.equal(inferToastTone("已自动跳过 3 首付费/需登录曲目"), "warning");
  assert.equal(inferToastTone("请先同步歌单，再移除歌曲"), "warning");
  assert.equal(inferToastTone("请输入新歌单名称"), "warning");
  assert.equal(inferToastTone("正在确认可下载音质…"), "warning");
  assert.equal(inferToastTone("当前暂不可执行此操作"), "warning");
  assert.equal(inferToastTone("警告：存在未保存修改"), "warning");

  assert.equal(inferToastTone("已加入 5 首下载任务"), "success");
  assert.equal(inferToastTone("音乐文件已删除"), "success");
  assert.equal(inferToastTone("下载记录已移除，已下载文件保留"), "success");
  assert.equal(inferToastTone("已刷新音乐库"), "success");
  assert.equal(inferToastTone("操作已完成"), "success");
  assert.equal(inferToastTone("已保存设置"), "success");
  assert.equal(inferToastTone("已更新搜索音源（3 个）"), "success");
  assert.equal(inferToastTone("已关闭睡眠定时"), "success");
  assert.equal(inferToastTone("已开启睡眠定时：15 分钟后暂停播放"), "success");
  assert.equal(inferToastTone("已设置：播完本首后停止播放"), "success");
  assert.equal(inferToastTone("已勾选第 1–10 集"), "success");
  assert.equal(inferToastTone("已全选当前分集"), "success");
  assert.equal(inferToastTone("已安排下一首播放：Example Song"), "success");
  assert.equal(inferToastTone("连接成功"), "success");

  assert.equal(inferToastTone("睡眠定时已结束，已停止播放"), "info");
  assert.equal(inferToastTone("当前未启用登录认证"), "info");
  assert.equal(inferToastTone(""), "info");
});

test("update-utils formats action mode and self-update stages accurately", () => {
  assert.equal(
    DOCKER_SOCK_COMPOSE_LINE,
    "- /var/run/docker.sock:/var/run/docker.sock",
  );
  assert.equal(
    DOCKER_SOCK_RUN_FLAG,
    "-v /var/run/docker.sock:/var/run/docker.sock",
  );
  assert.equal(getSelfUpdateActionMode(null), "hidden");
  assert.equal(
    getSelfUpdateActionMode({
      current_version: "1.0.0",
      current_commit: "abc",
      latest_version: "1.1.0",
      release_url: "",
      release_notes: "",
      published_at: "",
      has_update: true,
      checked_at: "",
      target: { mode: "docker", image: "ghcr.io/x/y:latest" },
      self_update: {
        supported: true,
        stage: "idle",
        progress: 0,
      },
    }),
    "primary",
  );
  assert.equal(
    getSelfUpdateActionMode({
      current_version: "1.1.0",
      current_commit: "abc",
      latest_version: "1.1.0",
      release_url: "",
      release_notes: "",
      published_at: "",
      has_update: false,
      checked_at: "",
      target: { mode: "docker", image: "ghcr.io/x/y:latest" },
      self_update: {
        supported: true,
        stage: "idle",
        progress: 0,
      },
    }),
    "up_to_date",
  );
  assert.equal(
    getSelfUpdateActionMode({
      current_version: "1.0.0",
      current_commit: "abc",
      latest_version: "1.1.0",
      release_url: "",
      release_notes: "",
      published_at: "",
      has_update: true,
      checked_at: "",
      target: { mode: "docker", image: "ghcr.io/x/y:latest" },
      self_update: {
        supported: false,
        reason: "未挂载 docker.sock",
        stage: "idle",
        progress: 0,
      },
    }),
    "disabled_hint",
  );

  const pulling = formatSelfUpdateState({
    supported: true,
    stage: "pulling",
    progress: 42,
    message: "Downloading layer",
  });
  assert.equal(pulling.isRunning, true);
  assert.equal(pulling.showProgress, true);
  assert.equal(pulling.progress, 42);
  assert.equal(pulling.detail, "Downloading layer");

  const restarting = formatSelfUpdateState({
    supported: true,
    stage: "restarting",
    progress: 95,
  });
  assert.equal(restarting.isRestarting, true);
  assert.equal(restarting.isRunning, true);

  const failed = formatSelfUpdateState({
    supported: true,
    stage: "failed",
    progress: 120,
    error: "pull denied",
  });
  assert.equal(failed.isFailed, true);
  assert.equal(failed.isRunning, false);
  assert.equal(failed.progress, 100);
  assert.equal(failed.detail, "pull denied");
});

test("self-update API helpers call expected endpoints and handle errors", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  try {
    globalThis.fetch = async (url, init = {}) => {
      calls.push({ url, method: init.method || "GET", cache: init.cache });
      if (url === "/api/system/update/apply" && init.method === "POST") {
        return new Response(
          JSON.stringify({
            supported: true,
            stage: "pulling",
            progress: 10,
            message: "开始拉取镜像",
          }),
          { status: 202, headers: { "Content-Type": "application/json" } },
        );
      }
      if (url === "/api/system/update/status") {
        return new Response(
          JSON.stringify({
            supported: true,
            stage: "restarting",
            progress: 95,
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }
      if (url === "/api/health") {
        return new Response(JSON.stringify({ ok: true }), { status: 200 });
      }
      return new Response("not found", { status: 404 });
    };

    const applied = await applySystemUpdate();
    assert.equal(applied.stage, "pulling");
    const status = await fetchSystemUpdateStatus();
    assert.equal(status.stage, "restarting");
    const healthy = await checkSystemHealth();
    assert.equal(healthy, true);

    assert.deepEqual(calls, [
      { url: "/api/system/update/apply", method: "POST", cache: undefined },
      { url: "/api/system/update/status", method: "GET", cache: undefined },
      { url: "/api/health", method: "GET", cache: "no-store" },
    ]);

    globalThis.fetch = async (url) => {
      if (url === "/api/system/update/apply") {
        return new Response(JSON.stringify({ detail: "更新任务已在进行中" }), {
          status: 409,
          headers: { "Content-Type": "application/json" },
        });
      }
      throw new TypeError("network down");
    };

    await assert.rejects(() => applySystemUpdate(), /更新任务已在进行中/);
    assert.equal(await checkSystemHealth(), false);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("formatGitHubTokenStatus classifies settings, env, generic configured, and default states", () => {
  assert.deepEqual(formatGitHubTokenStatus(null), {
    configured: false,
    saved: false,
    source: "",
    badgeText: "未配置（匿名 60 次/小时）",
    badgeTone: "default",
  });
  assert.deepEqual(formatGitHubTokenStatus(undefined), {
    configured: false,
    saved: false,
    source: "",
    badgeText: "未配置（匿名 60 次/小时）",
    badgeTone: "default",
  });

  assert.deepEqual(
    formatGitHubTokenStatus({
      github_token_configured: true,
      github_token_source: "settings",
      github_token_saved: true,
    }),
    {
      configured: true,
      saved: true,
      source: "settings",
      badgeText: "已配置（页面保存）",
      badgeTone: "configured",
    },
  );
  assert.deepEqual(formatGitHubTokenStatus({ github_token_saved: true }), {
    configured: true,
    saved: true,
    source: "",
    badgeText: "已配置（页面保存）",
    badgeTone: "configured",
  });
  assert.deepEqual(
    formatGitHubTokenStatus({
      github_token_configured: true,
      github_token_source: "env",
      github_token_saved: false,
    }),
    {
      configured: true,
      saved: false,
      source: "env",
      badgeText: "已配置（环境变量）",
      badgeTone: "configured",
    },
  );
  assert.deepEqual(
    formatGitHubTokenStatus({
      github_token_configured: true,
      github_token_source: "",
      github_token_saved: false,
    }),
    {
      configured: true,
      saved: false,
      source: "",
      badgeText: "已配置",
      badgeTone: "configured",
    },
  );
  assert.deepEqual(
    formatGitHubTokenStatus({
      github_token_configured: false,
      github_token_source: "env",
      github_token_saved: false,
    }),
    {
      configured: false,
      saved: false,
      source: "env",
      badgeText: "未配置（匿名 60 次/小时）",
      badgeTone: "default",
    },
  );
});

test("saveSystemUpdateSettings sends PUT /api/system/update/settings and parses response", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  try {
    globalThis.fetch = async (url, init = {}) => {
      calls.push({
        url,
        method: init.method || "GET",
        headers: init.headers,
        body: init.body ? JSON.parse(String(init.body)) : undefined,
      });
      if (url === "/api/system/update/settings" && init.method === "PUT") {
        const parsed = JSON.parse(String(init.body));
        if (parsed.clear_github_token) {
          return new Response(
            JSON.stringify({
              github_token_configured: false,
              github_token_source: "",
              github_token_saved: false,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          );
        }
        return new Response(
          JSON.stringify({
            github_token_configured: true,
            github_token_source: "settings",
            github_token_saved: true,
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }
      return new Response("not found", { status: 404 });
    };

    const saved = await saveSystemUpdateSettings({
      github_token: "ghp_test_token",
    });
    assert.deepEqual(saved, {
      github_token_configured: true,
      github_token_source: "settings",
      github_token_saved: true,
    });

    const cleared = await saveSystemUpdateSettings({
      clear_github_token: true,
    });
    assert.deepEqual(cleared, {
      github_token_configured: false,
      github_token_source: "",
      github_token_saved: false,
    });

    assert.equal(calls.length, 2);
    assert.equal(calls[0].url, "/api/system/update/settings");
    assert.equal(calls[0].method, "PUT");
    assert.equal(calls[0].headers["Content-Type"], "application/json");
    assert.equal(calls[0].headers["X-MeloKeep-Request"], "1");
    assert.deepEqual(calls[0].body, { github_token: "ghp_test_token" });
    assert.equal(calls[1].url, "/api/system/update/settings");
    assert.equal(calls[1].method, "PUT");
    assert.deepEqual(calls[1].body, { clear_github_token: true });

    globalThis.fetch = async () =>
      new Response(JSON.stringify({ detail: "仅管理员可修改" }), {
        status: 403,
        headers: { "Content-Type": "application/json" },
      });
    await assert.rejects(
      () => saveSystemUpdateSettings({ github_token: "bad" }),
      /仅管理员可修改/,
    );
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("fetchSystemHealth returns structured payload with boot_id and tolerates legacy or error responses", async () => {
  const originalFetch = globalThis.fetch;
  try {
    globalThis.fetch = async () =>
      new Response(
        JSON.stringify({
          ok: true,
          version: "v1.4.0",
          commit: "abc1234",
          boot_id: "boot-uuid-1",
          in_container: true,
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      );

    const modern = await fetchSystemHealth();
    assert.deepEqual(modern, {
      ok: true,
      backend: undefined,
      engine: undefined,
      version: "v1.4.0",
      commit: "abc1234",
      ref: undefined,
      build_time: undefined,
      sources: undefined,
      in_container: true,
      boot_id: "boot-uuid-1",
    });

    globalThis.fetch = async () =>
      new Response(JSON.stringify({ ok: true, version: "v1.3.0" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    const legacy = await fetchSystemHealth();
    assert.equal(legacy?.ok, true);
    assert.equal(legacy?.boot_id, undefined);
    assert.equal(legacy?.version, "v1.3.0");

    globalThis.fetch = async () =>
      new Response(JSON.stringify({ ok: false }), { status: 200 });
    assert.equal(await fetchSystemHealth(), null);

    globalThis.fetch = async () => new Response("bad gateway", { status: 502 });
    assert.equal(await fetchSystemHealth(), null);

    globalThis.fetch = async () => {
      throw new TypeError("connection refused");
    };
    assert.equal(await fetchSystemHealth(), null);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("isServerRestartRecovered requires new boot_id when baseline boot_id is present", () => {
  const baseline = {
    bootId: "boot-old-1",
    version: "v1.4.0",
    commit: "aaaa111",
  };
  const state = { sawDowntime: false };

  // Webhook mode: old container still responds healthy after 2.5s -> must NOT reload early.
  assert.equal(
    isServerRestartRecovered(
      baseline,
      { ok: true, boot_id: "boot-old-1", version: "v1.4.0", commit: "aaaa111" },
      state,
    ),
    false,
  );
  assert.equal(state.sawDowntime, false);

  // Transient failure followed by SAME old boot_id -> still must NOT reload.
  assert.equal(isServerRestartRecovered(baseline, null, state), false);
  assert.equal(state.sawDowntime, true);
  assert.equal(
    isServerRestartRecovered(
      baseline,
      { ok: true, boot_id: "boot-old-1", version: "v1.4.0", commit: "aaaa111" },
      state,
    ),
    false,
  );

  // Different boot_id (even with same version/commit, e.g. force-pull) -> recovered!
  assert.equal(
    isServerRestartRecovered(
      baseline,
      { ok: true, boot_id: "boot-new-2", version: "v1.4.0", commit: "aaaa111" },
      { sawDowntime: false },
    ),
    true,
  );
});

test("isServerRestartRecovered supports legacy servers without boot_id via downtime or build change", () => {
  const legacyBaseline = {
    bootId: "",
    version: "v1.3.0",
    commit: "1111111",
    hasHealthBaseline: true,
  };

  // Same version/commit without observed downtime -> must NOT reload early.
  const stateDowntime = { sawDowntime: false };
  assert.equal(
    isServerRestartRecovered(
      legacyBaseline,
      { ok: true, version: "v1.3.0", commit: "1111111" },
      stateDowntime,
    ),
    false,
  );
  // Health check drops during container restart -> records downtime.
  assert.equal(
    isServerRestartRecovered(legacyBaseline, null, stateDowntime),
    false,
  );
  assert.equal(stateDowntime.sawDowntime, true);
  // Server comes back up after downtime -> recovered!
  assert.equal(
    isServerRestartRecovered(
      legacyBaseline,
      { ok: true, version: "v1.3.0", commit: "1111111" },
      stateDowntime,
    ),
    true,
  );

  // Zero-downtime update where version or commit changed -> recovered!
  assert.equal(
    isServerRestartRecovered(
      legacyBaseline,
      { ok: true, version: "v1.4.0", commit: "1111111" },
      { sawDowntime: false },
    ),
    true,
  );
  assert.equal(
    isServerRestartRecovered(
      legacyBaseline,
      { ok: true, version: "v1.3.0", commit: "2222222" },
      { sawDowntime: false },
    ),
    true,
  );

  // Legacy server upgraded to newer server that now exposes boot_id -> recovered!
  assert.equal(
    isServerRestartRecovered(
      legacyBaseline,
      { ok: true, version: "v1.3.0", commit: "1111111", boot_id: "boot-new-1" },
      { sawDowntime: false },
    ),
    true,
  );

  // Downgrade from boot_id server to legacy server without boot_id requires downtime or build change.
  const downgradeState = { sawDowntime: false };
  assert.equal(
    isServerRestartRecovered(
      { bootId: "boot-1", version: "v1.4.0", commit: "2222222" },
      { ok: true, version: "v1.4.0", commit: "2222222" },
      downgradeState,
    ),
    false,
  );
  assert.equal(
    isServerRestartRecovered(
      { bootId: "boot-1", version: "v1.4.0", commit: "2222222" },
      null,
      downgradeState,
    ),
    false,
  );
  assert.equal(
    isServerRestartRecovered(
      { bootId: "boot-1", version: "v1.4.0", commit: "2222222" },
      { ok: true, version: "v1.4.0", commit: "2222222" },
      downgradeState,
    ),
    true,
  );
});

test("isServerRestartRecovered does not reload prematurely when pre-update health baseline was missing", () => {
  const missingBaseline = {
    bootId: "",
    version: "v1.4.0",
    commit: "aaaa111",
    hasHealthBaseline: false,
  };

  // Webhook mode where pre-update /api/health failed: first poll sees still-running old container's boot_id.
  // Must record observedBootId and return false rather than treating it as a new server.
  const state = { sawDowntime: false };
  assert.equal(
    isServerRestartRecovered(
      missingBaseline,
      { ok: true, boot_id: "boot-old-1", version: "v1.4.0", commit: "aaaa111" },
      state,
    ),
    false,
  );
  assert.equal(state.observedBootId, "boot-old-1");

  // Repeated response from the same old boot_id (even after a transient failure) must remain false.
  assert.equal(isServerRestartRecovered(missingBaseline, null, state), false);
  assert.equal(state.sawDowntime, true);
  assert.equal(
    isServerRestartRecovered(
      missingBaseline,
      { ok: true, boot_id: "boot-old-1", version: "v1.4.0", commit: "aaaa111" },
      state,
    ),
    false,
  );

  // Once boot_id changes to a new instance -> recovered!
  assert.equal(
    isServerRestartRecovered(
      missingBaseline,
      { ok: true, boot_id: "boot-new-2", version: "v1.4.0", commit: "aaaa111" },
      state,
    ),
    true,
  );

  // If downtime was ALREADY observed before entering waiting_restart (e.g., 502/disconnect during status poll),
  // the first healthy response with boot_id indicates the restarted server is back up.
  assert.equal(
    isServerRestartRecovered(
      missingBaseline,
      { ok: true, boot_id: "boot-new-3", version: "v1.4.0", commit: "aaaa111" },
      { sawDowntime: true },
    ),
    true,
  );

  // If version/commit changed even without pre-update health baseline -> recovered!
  assert.equal(
    isServerRestartRecovered(
      missingBaseline,
      { ok: true, boot_id: "boot-new-4", version: "v1.5.0", commit: "bbbb222" },
      { sawDowntime: false },
    ),
    true,
  );
});

test("isDowntimeStatusError treats network errors and 5xx proxy errors as downtime, not 4xx", () => {
  assert.equal(isDowntimeStatusError(new TypeError("Failed to fetch")), true);
  assert.equal(isDowntimeStatusError(new Error("socket hang up")), true);
  assert.equal(isDowntimeStatusError(new ApiError("Bad Gateway", 502)), true);
  assert.equal(
    isDowntimeStatusError(new ApiError("Service Unavailable", 503)),
    true,
  );
  assert.equal(
    isDowntimeStatusError(new ApiError("Gateway Timeout", 504)),
    true,
  );
  assert.equal(
    isDowntimeStatusError(new ApiError("Internal Server Error", 500)),
    true,
  );

  assert.equal(isDowntimeStatusError(new ApiError("Unauthorized", 401)), false);
  assert.equal(isDowntimeStatusError(new ApiError("Forbidden", 403)), false);
  assert.equal(isDowntimeStatusError(new ApiError("Not Found", 404)), false);
  assert.equal(isDowntimeStatusError(new ApiError("Conflict", 409)), false);
});

test("fetchSystemHealth aborts hanging fetch after timeoutMs and returns null", async () => {
  const originalFetch = globalThis.fetch;
  let capturedSignal = null;
  let abortedInFetch = false;
  try {
    globalThis.fetch = (_url, init = {}) =>
      new Promise((_resolve, reject) => {
        capturedSignal = init.signal ?? null;
        assert.ok(
          capturedSignal,
          "fetchSystemHealth must pass AbortSignal to fetch",
        );
        const onAbort = () => {
          abortedInFetch = true;
          reject(new DOMException("The operation was aborted.", "AbortError"));
        };
        if (capturedSignal.aborted) {
          onAbort();
          return;
        }
        capturedSignal.addEventListener("abort", onAbort, { once: true });
      });

    const startedAt = Date.now();
    const result = await fetchSystemHealth({ timeoutMs: 40 });
    const elapsedMs = Date.now() - startedAt;

    assert.equal(result, null);
    assert.equal(abortedInFetch, true);
    assert.equal(capturedSignal?.aborted, true);
    assert.ok(
      elapsedMs < 1000,
      `expected prompt abort around 40ms, took ${elapsedMs}ms`,
    );
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("fetchSystemHealth respects external AbortSignal and cleans up abort listeners", async () => {
  const originalFetch = globalThis.fetch;
  try {
    // 1. Mid-flight abort via external AbortController aborts well before timeoutMs.
    let innerSignal = null;
    let fetchAborted = false;
    globalThis.fetch = (_url, init = {}) =>
      new Promise((_resolve, reject) => {
        innerSignal = init.signal ?? null;
        innerSignal?.addEventListener(
          "abort",
          () => {
            fetchAborted = true;
            reject(
              new DOMException("The operation was aborted.", "AbortError"),
            );
          },
          { once: true },
        );
      });

    const external = new AbortController();
    let removedCount = 0;
    const origRemove = external.signal.removeEventListener.bind(
      external.signal,
    );
    external.signal.removeEventListener = (...args) => {
      removedCount += 1;
      return origRemove(...args);
    };

    const startedAt = Date.now();
    setTimeout(() => external.abort(), 25);
    const abortedResult = await fetchSystemHealth({
      timeoutMs: 5000,
      signal: external.signal,
    });
    const elapsedMs = Date.now() - startedAt;

    assert.equal(abortedResult, null);
    assert.equal(fetchAborted, true);
    assert.equal(innerSignal?.aborted, true);
    assert.ok(
      elapsedMs < 1000,
      `expected external abort around 25ms, took ${elapsedMs}ms`,
    );
    assert.equal(removedCount, 1);

    // 2. Pre-aborted external signal returns null immediately without calling fetch.
    let fetchCalls = 0;
    globalThis.fetch = async () => {
      fetchCalls += 1;
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    };
    const alreadyAborted = new AbortController();
    alreadyAborted.abort();
    assert.equal(
      await fetchSystemHealth({ signal: alreadyAborted.signal }),
      null,
    );
    assert.equal(fetchCalls, 0);

    // 3. Successful fetch cleans up external signal listener and does not leak timer.
    const liveExternal = new AbortController();
    let liveRemovedCount = 0;
    const origLiveRemove = liveExternal.signal.removeEventListener.bind(
      liveExternal.signal,
    );
    liveExternal.signal.removeEventListener = (...args) => {
      liveRemovedCount += 1;
      return origLiveRemove(...args);
    };
    const okHealth = await fetchSystemHealth({
      timeoutMs: 5000,
      signal: liveExternal.signal,
    });
    assert.equal(okHealth?.ok, true);
    assert.equal(liveRemovedCount, 1);

    // 4. Non-positive timeoutMs returns null immediately without issuing fetch.
    const callsBeforeZero = fetchCalls;
    assert.equal(await fetchSystemHealth({ timeoutMs: 0 }), null);
    assert.equal(fetchCalls, callsBeforeZero);
  } finally {
    globalThis.fetch = originalFetch;
  }
});
