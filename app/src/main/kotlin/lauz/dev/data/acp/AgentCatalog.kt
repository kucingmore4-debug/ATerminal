package lauz.dev.data.acp

import android.content.Context
import android.content.SharedPreferences
import lauz.dev.core.json.Json

/**
 * Katalog coding agent yang bisa dipasang di Ubuntu (proot) dan
 * diajak ngobrol lewat ACP. Install/login memakai installer resmi
 * masing-masing agent di dalam rootfs, bukan dibundel di APK.
 */
object AgentCatalog {

    data class Agent(
        @JvmField val id: String,
        @JvmField val name: String,
        @JvmField val icon: String,
        @JvmField val subtitle: String,
        @JvmField val description: String,
        @JvmField val warning: String,
        @JvmField val binary: String,
        @JvmField val versionCommand: String,
        @JvmField val installScript: String,
        @JvmField val installSteps: String,
        @JvmField val loginCommand: String,
        @JvmField val acpCommand: String,
        @JvmField val latestUrl: String,
        @JvmField val custom: Boolean)

    /**
     * Matikan progress bawaan installer (curl ####, apt fancy, npm bar):
     * progress yang tampil cukup punya kita. Fungsi shell diekspor supaya
     * installer resmi yang diunduh (bash) ikut senyap, bukan cuma script kita.
     */
    @JvmField
    val QUIET: String =
            "export DEBIAN_FRONTEND=noninteractive\n" +
                    "export npm_config_progress=false\n" +
                    "export npm_config_loglevel=error\n" +
                    "export PIP_PROGRESS_BAR=off\n" +
                    "export GIT_TERMINAL_PROGRESS=0\n" +
                    "curl() { local a; local args=(); for a in \"${'$'}@\"; do\n" +
                    "  case \"${'$'}a\" in -#|--progress-bar) continue;; esac\n" +
                    "  if [[ \"${'$'}a\" == -* && \"${'$'}a\" != --* && \"${'$'}a\" == *#* ]]; then\n" +
                    "    a=\"${'$'}{a//#/}\"; [ \"${'$'}a\" = \"-\" ] && continue; fi\n" +
                    "  args+=(\"${'$'}a\"); done\n" +
                    "  command curl --no-progress-meter \"${'$'}{args[@]}\"; }\n" +
                    "export -f curl\n" +
                    "wget() { local a; local args=(); for a in \"${'$'}@\"; do\n" +
                    "  case \"${'$'}a\" in --progress|--progress=*) continue;; esac\n" +
                    "  args+=(\"${'$'}a\"); done\n" +
                    "  command wget -q \"${'$'}{args[@]}\"; }\n" +
                    "export -f wget\n" +
                    "apt-get() { command apt-get -qq" +
                    " -o Dpkg::Progress-Fancy=0 -o APT::Color=0 \"${'$'}@\"; }\n" +
                    "export -f apt-get\n" +
                    "unzip() { command unzip -q \"${'$'}@\"; }\n" +
                    "export -f unzip\n"

    private val BASE_CORE: String =
            "set -eo pipefail\n" + QUIET +
                    "trap 'echo \"== Failed command (exit ${'$'}?): ${'$'}BASH_COMMAND ==\"' ERR\n" +
                    "echo '==STAGE:BASE=='\n" +
                    "MISSING_PKGS=''\n" +
                    "for pair in curl:curl wget:wget git:git rg:ripgrep" +
                    " unzip:unzip tar:tar gzip:gzip xz:xz-utils file:file" +
                    " jq:jq bash:bash ps:procps sha256sum:coreutils" +
                    " mktemp:coreutils uname:coreutils find:findutils" +
                    " grep:grep sed:sed awk:gawk which:debianutils" +
                    " ldd:libc-bin getconf:libc-bin python3:python3; do\n" +
                    "  tool=${'$'}{pair%%:*}; pkg=${'$'}{pair##*:}\n" +
                    "  type -P \"${'$'}tool\" >/dev/null 2>&1" +
                    " || MISSING_PKGS=\"${'$'}MISSING_PKGS ${'$'}pkg\"\n" +
                    "done\n" +
                    "[ -f /etc/ssl/certs/ca-certificates.crt ]" +
                    " || MISSING_PKGS=\"${'$'}MISSING_PKGS ca-certificates\"\n" +
                    "if [ -n \"${'$'}MISSING_PKGS\" ]; then\n" +
                    "  echo \"== Installing base packages:${'$'}MISSING_PKGS ==\"\n" +
                    "  dpkg --configure -a >/dev/null 2>&1 || true\n" +
                    "  apt-get -qq -o Dpkg::Progress-Fancy=0 update || true\n" +
                    "  apt-get -qq -o Dpkg::Progress-Fancy=0 install -y ${'$'}MISSING_PKGS\n" +
                    "fi\n" +
                    "unset MISSING_PKGS pair tool pkg\n"

    private val BASE: String =
            BASE_CORE + "echo '==STAGE:BASE-DONE=='\n"

    // Node check must never kill the script: with pipefail, probing a
    // missing node in a pipeline exits 127 under set -e before the
    // install branch is reached (the v8.2 Codex failure).
    private val NODE: String =
            "NODE_MAJOR=0\n" +
                    "if type -P node >/dev/null 2>&1; then\n" +
                    "  NODE_MAJOR=${'$'}(node -v 2>/dev/null" +
                    " | sed 's/^v\\([0-9]*\\).*/\\1/') || NODE_MAJOR=0\n" +
                    "  [ -n \"${'$'}NODE_MAJOR\" ] || NODE_MAJOR=0\n" +
                    "fi\n" +
                    "if [ \"${'$'}NODE_MAJOR\" -lt 22 ]" +
                    " || ! type -P npm >/dev/null 2>&1; then\n" +
                    "  echo '== Installing Node.js 22 =='" + "\n" +
                    "  if curl -fsSL --no-progress-meter" +
                    " https://deb.nodesource.com/setup_22.x" +
                    " -o /tmp/nodesource-setup.sh" +
                    " && bash /tmp/nodesource-setup.sh" +
                    " && apt-get -qq -o Dpkg::Progress-Fancy=0" +
                    " install -y nodejs; then\n" +
                    "    echo '== Node.js installed from NodeSource =='" + "\n" +
                    "  else\n" +
                    "    echo '== NodeSource failed, falling back to" +
                    " Ubuntu nodejs + npm =='" + "\n" +
                    "    apt-get -qq -o Dpkg::Progress-Fancy=0 update" +
                    " || true\n" +
                    "    apt-get -qq -o Dpkg::Progress-Fancy=0" +
                    " install -y nodejs npm || true\n" +
                    "  fi\n" +
                    "  hash -r\n" +
                    "fi\n" +
                    "if ! type -P node >/dev/null 2>&1; then\n" +
                    "  echo '== ERROR: node is still missing after" +
                    " the Node.js install step =='" + "\n" +
                    "  exit 1\n" +
                    "fi\n" +
                    "if ! type -P npm >/dev/null 2>&1; then\n" +
                    "  echo '== ERROR: npm is still missing after" +
                    " the Node.js install step =='" + "\n" +
                    "  exit 1\n" +
                    "fi\n" +
                    "echo \"== Node ${'$'}(node -v), npm ${'$'}(npm -v) ==\"\n" +
                    "unset NODE_MAJOR\n" +
                    "echo '==STAGE:BASE-DONE=='\n"

    @JvmStatic
    fun builtins(): List<Agent> {
        val agents = ArrayList<Agent>()
        agents.add(Agent(
                "opencode", "OpenCode", "", "Terminal coding agent",
                "OpenCode runs right in this chat: it reads your code, " +
                        "runs commands, and edits files with its own tools. " +
                        "Many free models; sign in with opencode auth login.",
                "OpenCode is built with Bun, which Android kills on some phones " +
                        "(\"Bad system call\"). If that happens, other agents still work.",
                "opencode", "opencode --version",
                BASE + "echo '==STAGE:DOWNLOAD=='\n" +
                        "echo '== Downloading OpenCode =='" + "\n" +
                        "curl -fsSL --no-progress-meter https://opencode.ai/v2/install -o /tmp/agent-install.sh\n" +
                        "echo '==STAGE:INSTALL=='\n" +
                        "bash /tmp/agent-install.sh\n" +
                        "export PATH=\"${'$'}HOME/.opencode/bin:${'$'}HOME/.local/bin:${'$'}PATH\"\n" +
                        "echo '==STAGE:VERIFY=='\n" +
                        "opencode --version\n",
                "1. Base packages: curl, git, ripgrep, unzip, tar, gzip, xz, file, jq, python3\n" +
                        "2. Download the OpenCode release from opencode.ai and install it",
                "opencode auth login",
                "opencode acp",
                "https://api.github.com/repos/anomalyco/opencode/releases/latest",
                false))
        agents.add(Agent(
                "claude", "Claude", "", "Anthropic coding CLI",
                "Claude Code by Anthropic, via the official ACP adapter. " +
                        "Sign in with your Claude account or an Anthropic API key.",
                "Requires a Claude subscription or Anthropic API credit. " +
                        "The adapter installs Node.js 22 and the Claude Code binary (~200 MB).",
                "claude-agent-acp", "claude-agent-acp --cli --version",
                BASE_CORE + NODE +
                        "echo '== Installing the Claude ACP adapter =='\n" +
                        "echo '==STAGE:DOWNLOAD=='\n" +
                        "TARBALL=${'$'}(npm pack @agentclientprotocol/claude-agent-acp --silent --pack-destination /tmp | tail -n 1)\n" +
                        "echo '==STAGE:INSTALL=='\n" +
                        "npm install -g --no-progress --loglevel=error \"/tmp/${'$'}TARBALL\"\n" +
                        "echo '==STAGE:VERIFY=='\n" +
                        "claude-agent-acp --cli --version\n",
                "1. Base packages: curl, git, ripgrep, unzip, tar, gzip, xz, file, jq, python3\n" +
                        "2. Node.js 22 (if not already installed)\n" +
                        "3. npm: @agentclientprotocol/claude-agent-acp",
                "claude-agent-acp --cli auth login --claudeai",
                "claude-agent-acp",
                "https://registry.npmjs.org/@agentclientprotocol/claude-agent-acp/latest",
                false))
        agents.add(Agent(
                "codex", "Codex", "", "OpenAI coding agent",
                "Codex by OpenAI, via the official ACP adapter. " +
                        "Sign in with a ChatGPT account (device code) or an OpenAI API key.",
                "Requires a ChatGPT subscription or OpenAI API credit. " +
                        "The adapter installs Node.js 22 and the Codex binary.",
                "codex-acp", "codex-acp --version",
                BASE_CORE + NODE +
                        "echo '== Installing the Codex ACP adapter =='\n" +
                        "echo '==STAGE:DOWNLOAD=='\n" +
                        "TARBALL=${'$'}(npm pack @agentclientprotocol/codex-acp --silent --pack-destination /tmp | tail -n 1)\n" +
                        "echo '==STAGE:INSTALL=='\n" +
                        "npm install -g --no-progress --loglevel=error \"/tmp/${'$'}TARBALL\"\n" +
                        "echo '==STAGE:VERIFY=='\n" +
                        "codex-acp --version\n",
                "1. Base packages: curl, git, ripgrep, unzip, tar, gzip, xz, file, jq, python3\n" +
                        "2. Node.js 22 (if not already installed)\n" +
                        "3. npm: @agentclientprotocol/codex-acp",
                "codex-acp cli login --device-auth",
                "codex-acp",
                "https://registry.npmjs.org/@agentclientprotocol/codex-acp/latest",
                false))
        agents.add(Agent(
                "kiro", "Kiro CLI", "", "AWS coding assistant",
                "Kiro CLI by AWS, with built-in ACP. Sign in with a Kiro / AWS Builder ID account.",
                "Requires a Kiro account. The official Kiro installer decides whether " +
                        "this phone architecture is supported; on failure its output is shown as-is.",
                "kiro-cli", "kiro-cli --version",
                BASE + "echo '==STAGE:DOWNLOAD=='\n" +
                        "echo '== Downloading Kiro CLI =='" + "\n" +
                        "curl -fsSL --no-progress-meter https://cli.kiro.dev/install -o /tmp/agent-install.sh\n" +
                        "echo '==STAGE:INSTALL=='\n" +
                        "bash /tmp/agent-install.sh\n" +
                        "export PATH=\"${'$'}HOME/.local/bin:${'$'}PATH\"\n" +
                        "echo '==STAGE:VERIFY=='\n" +
                        "kiro-cli --version\n",
                "1. Base packages: curl, git, ripgrep, unzip, tar, gzip, xz, file, jq, python3\n" +
                        "2. Download Kiro CLI from cli.kiro.dev and install it",
                "kiro-cli login",
                "kiro-cli acp", "",
                false))
        agents.add(Agent(
                "copilot", "GitHub Copilot", "", "AI pair programmer",
                "GitHub Copilot CLI, with built-in ACP (public preview). " +
                        "Sign in with a GitHub account that has Copilot.",
                "Requires a GitHub Copilot subscription. Copilot ACP is still in public preview " +
                        "from GitHub, so its behavior may change.",
                "copilot", "copilot --version",
                BASE_CORE + NODE +
                        "echo '== Installing GitHub Copilot CLI =='\n" +
                        "echo '==STAGE:DOWNLOAD=='\n" +
                        "TARBALL=${'$'}(npm pack @github/copilot --silent --pack-destination /tmp | tail -n 1)\n" +
                        "echo '==STAGE:INSTALL=='\n" +
                        "npm install -g --no-progress --loglevel=error \"/tmp/${'$'}TARBALL\"\n" +
                        "echo '==STAGE:VERIFY=='\n" +
                        "copilot --version\n",
                "1. Base packages: curl, git, ripgrep, unzip, tar, gzip, xz, file, jq, python3\n" +
                        "2. Node.js 22 (if not already installed)\n" +
                        "3. npm: @github/copilot",
                "copilot login --device-code",
                "copilot --acp --stdio",
                "https://registry.npmjs.org/@github/copilot/latest",
                false))
        agents.add(Agent(
                "antigravity", "Antigravity", "Λ", "Google agentic CLI",
                "Antigravity CLI (agy) by Google, with built-in ACP. " +
                        "Sign in with your Google account.",
                "Antigravity sign-in usually stores its token in the system keyring; " +
                        "there is no keyring in Ubuntu under proot, so sign-in may need to be " +
                        "repeated or may fail. GEMINI_API_KEY also works.",
                "agy", "agy --version",
                BASE + "echo '==STAGE:DOWNLOAD=='\n" +
                        "echo '== Downloading Antigravity CLI =='" + "\n" +
                        "curl -fsSL --no-progress-meter https://antigravity.google/cli/install.sh -o /tmp/agent-install.sh\n" +
                        "echo '==STAGE:INSTALL=='\n" +
                        "bash /tmp/agent-install.sh\n" +
                        "export PATH=\"${'$'}HOME/.local/bin:${'$'}PATH\"\n" +
                        "echo '==STAGE:VERIFY=='\n" +
                        "agy --version\n",
                "1. Base packages: curl, git, ripgrep, unzip, tar, gzip, xz, file, jq, python3\n" +
                        "2. Download Antigravity CLI from antigravity.google and install it",
                "agy acp --login",
                "agy acp", "",
                false))
        return agents
    }

    // ---------- custom agent ----------

    private const val PREFS = "agents"
    private const val KEY_CUSTOM = "customAgents"

    @JvmStatic
    fun all(context: Context): List<Agent> {
        val agents = ArrayList(builtins())
        agents.addAll(custom(context))
        return agents
    }

    @JvmStatic
    fun custom(context: Context): List<Agent> {
        val agents = ArrayList<Agent>()
        val raw = prefs(context).getString(KEY_CUSTOM, "[]")
        try {
            val items = Json.arr(Json.parse(raw ?: "[]")) ?: return agents
            for (item in items) {
                val map = Json.obj(item) ?: continue
                val name = Json.str(map, "name", "Custom agent")
                    ?: "Custom agent"
                val acp = Json.str(map, "acp", "") ?: ""
                if (acp.isEmpty()) continue
                val binary = acp.trim().split(Regex("\\s+"))[0]
                agents.add(Agent(
                    Json.str(map, "id", "custom-" + name.hashCode())
                        ?: ("custom-" + name.hashCode()),
                    name, "+", "Custom agent",
                    "Custom agent with ACP command: " + acp,
                    "",
                    binary,
                    binary + " --version",
                    Json.str(map, "install", "") ?: "",
                    "Your own custom install command.",
                    Json.str(map, "login", "") ?: "",
                    acp, "",
                    true))
            }
        } catch (ignored: Exception) {
            // Data rusak dianggap kosong, jangan crash.
        }
        return agents
    }

    @JvmStatic
    fun addCustom(context: Context, name: String, acpCommand: String,
                  installCommand: String?, loginCommand: String?) {
        val items = readCustomRaw(context)
        items.add(Json.map(
            "id", "custom-" + System.currentTimeMillis(),
            "name", name,
            "acp", acpCommand,
            "install", installCommand ?: "",
            "login", loginCommand ?: ""))
        prefs(context).edit()
            .putString(KEY_CUSTOM, Json.stringify(items)).apply()
    }

    @JvmStatic
    fun removeCustom(context: Context, id: String) {
        val kept = ArrayList<Any?>()
        for (item in readCustomRaw(context)) {
            val map = Json.obj(item)
            if (map != null && id == Json.str(map, "id")) continue
            kept.add(item)
        }
        prefs(context).edit()
            .putString(KEY_CUSTOM, Json.stringify(kept)).apply()
    }

    private fun readCustomRaw(context: Context): MutableList<Any?> {
        return try {
            val items = Json.arr(
                Json.parse(prefs(context).getString(KEY_CUSTOM, "[]") ?: "[]"))
            if (items == null) ArrayList() else ArrayList(items)
        } catch (e: Exception) {
            ArrayList()
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Script deteksi: satu baris "id<TAB>path" per agent terpasang. */
    @JvmStatic
    fun detectScript(agents: List<Agent>): String {
        val script = StringBuilder()
        for (agent in agents) {
            script.append("p=${'$'}(command -v ")
                .append(shellWord(agent.binary))
                .append(" 2>/dev/null) && printf '%s\\t%s\\n' '")
                .append(agent.id).append("' \"${'$'}p\"\n")
        }
        script.append("true\n")
        return script.toString()
    }

    private fun shellWord(word: String): String =
        word.replace(Regex("[^A-Za-z0-9_./-]"), "")
}
