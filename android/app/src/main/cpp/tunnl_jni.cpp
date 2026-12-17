// JNI bridge between the Kotlin VpnService (com.itsash.tunnl.Engine) and the OpenVPN 3 core.
//
// Packets never cross JNI: Kotlin hands the tun fd over once (establish), then the core reads,
// encrypts and sends on its own asio thread. Only control calls, events and logs cross.

#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include <ovpncli.hpp>
#include <openvpn/client/dns_options.hpp>

using namespace openvpn;

namespace {

JavaVM *g_vm = nullptr;
std::once_flag g_init_once;
ClientAPI::OpenVPNClientHelper *g_helper = nullptr; // keeps the core's process init alive

constexpr const char *kTag = "tunnl";

// Attach the current native thread if needed; detach it again when the thread ends.
struct EnvScope
{
    JNIEnv *env = nullptr;
    EnvScope()
    {
        if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED)
        {
            g_vm->AttachCurrentThread(&env, nullptr);
            thread_local struct Detach
            {
                ~Detach() { g_vm->DetachCurrentThread(); }
            } detach;
        }
    }
};

std::string to_std(JNIEnv *env, jstring s)
{
    if (!s)
        return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c)
        env->ReleaseStringUTFChars(s, c);
    return out;
}

// Modified UTF-8 breaks on invalid bytes, so build Java strings from UTF-8 via bytes.
jstring to_java(JNIEnv *env, const std::string &s)
{
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    static jclass str_cls = static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/String")));
    static jmethodID ctor = env->GetMethodID(str_cls, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto out = static_cast<jstring>(env->NewObject(str_cls, ctor, bytes, charset));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    return out;
}

bool clear_exception(JNIEnv *env)
{
    if (!env->ExceptionCheck())
        return false;
    env->ExceptionDescribe();
    env->ExceptionClear();
    return true;
}

class Client : public ClientAPI::OpenVPNClient
{
  public:
    Client(JNIEnv *env, jobject host)
    {
        host_ = env->NewGlobalRef(host);
        jclass cls = env->GetObjectClass(host);
        protect_ = env->GetMethodID(cls, "protect", "(I)Z");
        establish_ = env->GetMethodID(cls, "establish", "(Ljava/lang/String;)I");
        local_nets_ = env->GetMethodID(cls, "localNetworks", "(Z)[Ljava/lang/String;");
        event_ = env->GetMethodID(cls, "onEvent", "(Ljava/lang/String;Ljava/lang/String;ZZ)V");
        log_ = env->GetMethodID(cls, "onLog", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
    }

    ~Client() override
    {
        EnvScope s;
        s.env->DeleteGlobalRef(host_);
    }

    // ---- tun builder: collect everything, hand it to Kotlin in one call at establish ----

    bool tun_builder_new() override
    {
        tun_.str({});
        tun_.clear();
        return true;
    }

    bool tun_builder_set_layer(int layer) override
    {
        return layer == 3 || layer == 0; // Android VpnService is layer 3 only
    }

    bool tun_builder_set_remote_address(const std::string &address, bool ipv6) override
    {
        tun_ << "remote " << address << ' ' << ipv6 << '\n';
        return true;
    }

    bool tun_builder_add_address(const std::string &address, int prefix, const std::string &, bool ipv6, bool) override
    {
        tun_ << "addr " << address << ' ' << prefix << ' ' << ipv6 << '\n';
        return true;
    }

    bool tun_builder_reroute_gw(bool ipv4, bool ipv6, unsigned int) override
    {
        if (ipv4)
            tun_ << "route 0.0.0.0 0 0\n";
        if (ipv6)
            tun_ << "route :: 0 1\n";
        return true;
    }

    bool tun_builder_add_route(const std::string &address, int prefix, int, bool ipv6) override
    {
        tun_ << "route " << address << ' ' << prefix << ' ' << ipv6 << '\n';
        return true;
    }

    bool tun_builder_exclude_route(const std::string &address, int prefix, int, bool ipv6) override
    {
        tun_ << "exclude " << address << ' ' << prefix << ' ' << ipv6 << '\n';
        return true;
    }

    bool tun_builder_set_dns_options(const DnsOptions &dns) override
    {
        // Android has one global resolver list and no split DNS: prefer servers without
        // domain restrictions, fall back to all servers.
        bool any_global = false;
        for (const auto &[prio, srv] : dns.servers)
            any_global |= srv.domains.empty();
        for (const auto &[prio, srv] : dns.servers)
        {
            if (any_global && !srv.domains.empty())
                continue;
            for (const auto &a : srv.addresses)
                tun_ << "dns " << a.address << '\n';
        }
        for (const auto &d : dns.search_domains)
            tun_ << "domain " << d.domain << '\n';
        return true;
    }

    bool tun_builder_set_mtu(int mtu) override
    {
        tun_ << "mtu " << mtu << '\n';
        return true;
    }

    bool tun_builder_set_session_name(const std::string &name) override
    {
        tun_ << "session " << name << '\n';
        return true;
    }

    bool tun_builder_set_proxy_http(const std::string &host, int port) override
    {
        tun_ << "proxy " << host << ' ' << port << '\n';
        return true;
    }

    bool tun_builder_set_proxy_https(const std::string &host, int port) override
    {
        return tun_builder_set_proxy_http(host, port);
    }

    bool tun_builder_add_proxy_bypass(const std::string &) override { return true; }
    bool tun_builder_set_proxy_auto_config_url(const std::string &) override { return true; }
    bool tun_builder_add_wins_server(const std::string &) override { return true; }
    bool tun_builder_set_allow_family(int, bool) override { return true; } // leak-safe default
    bool tun_builder_set_allow_local_dns(bool) override { return true; }
    bool tun_builder_persist() override { return true; }
    void tun_builder_establish_lite() override {}
    void tun_builder_teardown(bool) override {}

    int tun_builder_establish() override
    {
        EnvScope s;
        jstring cfg = to_java(s.env, tun_.str());
        jint fd = s.env->CallIntMethod(host_, establish_, cfg);
        s.env->DeleteLocalRef(cfg);
        return clear_exception(s.env) ? -1 : fd;
    }

    std::vector<std::string> tun_builder_get_local_networks(bool ipv6) override
    {
        std::vector<std::string> out;
        EnvScope s;
        auto arr = static_cast<jobjectArray>(s.env->CallObjectMethod(host_, local_nets_, static_cast<jboolean>(ipv6)));
        if (clear_exception(s.env) || !arr)
            return out;
        for (jsize i = 0, n = s.env->GetArrayLength(arr); i < n; ++i)
        {
            auto js = static_cast<jstring>(s.env->GetObjectArrayElement(arr, i));
            out.push_back(to_std(s.env, js));
            s.env->DeleteLocalRef(js);
        }
        s.env->DeleteLocalRef(arr);
        return out;
    }

    // ---- client callbacks ----

    bool socket_protect(openvpn_io::detail::socket_type socket, std::string, bool) override
    {
        EnvScope s;
        jboolean ok = s.env->CallBooleanMethod(host_, protect_, static_cast<jint>(socket));
        return !clear_exception(s.env) && ok;
    }

    void event(const ClientAPI::Event &ev) override
    {
        EnvScope s;
        jstring n = to_java(s.env, ev.name);
        jstring i = to_java(s.env, ev.info);
        s.env->CallVoidMethod(host_, event_, n, i, static_cast<jboolean>(ev.error), static_cast<jboolean>(ev.fatal));
        s.env->DeleteLocalRef(n);
        s.env->DeleteLocalRef(i);
        clear_exception(s.env);
    }

    void log(const ClientAPI::LogInfo &li) override
    {
        EnvScope s;
        jstring t = to_java(s.env, li.text);
        s.env->CallVoidMethod(host_, log_, t);
        s.env->DeleteLocalRef(t);
        clear_exception(s.env);
    }

    void acc_event(const ClientAPI::AppCustomControlMessageEvent &) override {}

    bool pause_on_connection_timeout() override { return false; }

    void external_pki_cert_request(ClientAPI::ExternalPKICertRequest &req) override
    {
        req.error = true;
        req.errorText = "External PKI (certificates from Android key store) is not supported";
    }

    void external_pki_sign_request(ClientAPI::ExternalPKISignRequest &req) override
    {
        req.error = true;
        req.errorText = "External PKI is not supported";
    }

  private:
    jobject host_ = nullptr;
    jmethodID protect_{}, establish_{}, local_nets_{}, event_{}, log_{};
    std::ostringstream tun_;
};

void ensure_init()
{
    std::call_once(g_init_once, [] { g_helper = new ClientAPI::OpenVPNClientHelper(); });
}

Client *as_client(jlong h)
{
    return reinterpret_cast<Client *>(h);
}

std::string kv(const char *k, const std::string &v)
{
    std::string line(k);
    line += '=';
    for (char c : v)
        line += (c == '\n' ? ' ' : c);
    line += '\n';
    return line;
}

std::string kv(const char *k, bool v)
{
    return kv(k, std::string(v ? "1" : "0"));
}

// Options from Kotlin: alternating key, value strings.
void apply_options(JNIEnv *env, jobjectArray opts, ClientAPI::Config &cfg, ClientAPI::ProvideCreds &creds)
{
    if (!opts)
        return;
    for (jsize i = 0, n = env->GetArrayLength(opts); i + 1 < n; i += 2)
    {
        auto jk = static_cast<jstring>(env->GetObjectArrayElement(opts, i));
        auto jv = static_cast<jstring>(env->GetObjectArrayElement(opts, i + 1));
        const std::string k = to_std(env, jk), v = to_std(env, jv);
        env->DeleteLocalRef(jk);
        env->DeleteLocalRef(jv);
        const bool on = v == "1";
        if (k == "username") creds.username = v;
        else if (k == "password") creds.password = v;
        else if (k == "response") creds.response = v;
        else if (k == "cookie") creds.dynamicChallengeCookie = v;
        else if (k == "keyPassword") cfg.privateKeyPassword = v;
        else if (k == "allowLan") cfg.allowLocalLanAccess = on;
        else if (k == "routeEmulation") cfg.enableRouteEmulation = on;
        else if (k == "legacy") cfg.enableLegacyAlgorithms = on;
        else if (k == "nonPreferred") cfg.enableNonPreferredDCAlgorithms = on;
        else if (k == "compression") cfg.compressionMode = v;
        else if (k == "proto") cfg.protoOverride = v;
        else if (k == "ipv6") cfg.allowUnusedAddrFamilies = v;
        else if (k == "server") cfg.serverOverride = v;
        else if (k == "timeout") cfg.connTimeout = std::atoi(v.c_str());
        else if (k == "gui") cfg.guiVersion = v;
        else if (k == "platform") cfg.platformVersion = v;
        else if (k == "tlsMin") cfg.tlsVersionMinOverride = v;
        else if (k == "certProfile") cfg.tlsCertProfileOverride = v;
    }
}

std::string eval_to_text(const ClientAPI::EvalConfig &e)
{
    std::string out;
    out += kv("error", e.error);
    out += kv("message", e.message);
    out += kv("profileName", e.profileName);
    out += kv("friendlyName", e.friendlyName);
    out += kv("userlockedUsername", e.userlockedUsername);
    out += kv("autologin", e.autologin);
    out += kv("externalPki", e.externalPki);
    out += kv("staticChallenge", e.staticChallenge);
    out += kv("staticChallengeEcho", e.staticChallengeEcho);
    out += kv("privateKeyPasswordRequired", e.privateKeyPasswordRequired);
    out += kv("allowPasswordSave", e.allowPasswordSave);
    out += kv("remoteHost", e.remoteHost);
    out += kv("remotePort", e.remotePort);
    out += kv("remoteProto", e.remoteProto);
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *)
{
    g_vm = vm;
    return JNI_VERSION_1_6;
}

// Parse a profile without connecting: needed credentials, server, errors.
JNIEXPORT jstring JNICALL Java_com_itsash_tunnl_Engine_nativeEval(JNIEnv *env, jclass, jstring profile)
{
    ensure_init();
    try
    {
        ClientAPI::Config cfg;
        cfg.content = to_std(env, profile);
        ClientAPI::EvalConfig e = g_helper->eval_config(cfg);
        return to_java(env, eval_to_text(e));
    }
    catch (const std::exception &ex)
    {
        ClientAPI::EvalConfig e;
        e.error = true;
        e.message = ex.what();
        return to_java(env, eval_to_text(e));
    }
}

JNIEXPORT jstring JNICALL Java_com_itsash_tunnl_Engine_nativeVersion(JNIEnv *env, jclass)
{
    ensure_init();
    return to_java(env, ClientAPI::OpenVPNClientHelper::platform() + "\n" + ClientAPI::OpenVPNClientHelper::copyright());
}

JNIEXPORT jlong JNICALL Java_com_itsash_tunnl_Engine_nativeCreate(JNIEnv *env, jclass, jobject host)
{
    ensure_init();
    return reinterpret_cast<jlong>(new Client(env, host));
}

JNIEXPORT void JNICALL Java_com_itsash_tunnl_Engine_nativeDestroy(JNIEnv *, jclass, jlong h)
{
    delete as_client(h);
}

// Blocks on the calling thread until the session ends. Returns "" or an error message.
JNIEXPORT jstring JNICALL Java_com_itsash_tunnl_Engine_nativeConnect(JNIEnv *env, jclass, jlong h, jstring profile, jobjectArray opts)
{
    Client *c = as_client(h);
    try
    {
        ClientAPI::Config cfg;
        ClientAPI::ProvideCreds creds;
        cfg.content = to_std(env, profile);
        cfg.tunPersist = true;          // keep the tun up across reconnects: no leaks, no flicker
        cfg.googleDnsFallback = true;   // redirect-gateway without pushed DNS still resolves
        cfg.synchronousDnsLookup = false;
        cfg.autologinSessions = true;
        cfg.retryOnAuthFailed = false;
        cfg.info = true;
        cfg.ssoMethods = "openurl,webauth,crtext";
        cfg.compressionMode = "asym";
        cfg.connTimeout = 0;
        apply_options(env, opts, cfg, creds);

        ClientAPI::EvalConfig e = c->eval_config(cfg);
        if (e.error)
            return to_java(env, e.message.empty() ? "Profile error" : e.message);
        if (!creds.username.empty() || !creds.password.empty() || !creds.response.empty() || !creds.dynamicChallengeCookie.empty())
        {
            ClientAPI::Status st = c->provide_creds(creds);
            if (st.error)
                return to_java(env, st.message);
        }
        ClientAPI::Status st = c->connect();
        if (st.error)
            return to_java(env, st.message.empty() ? st.status : st.message);
        return to_java(env, "");
    }
    catch (const std::exception &ex)
    {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "connect: %s", ex.what());
        return to_java(env, ex.what());
    }
}

JNIEXPORT void JNICALL Java_com_itsash_tunnl_Engine_nativeStop(JNIEnv *, jclass, jlong h)
{
    as_client(h)->stop();
}

JNIEXPORT void JNICALL Java_com_itsash_tunnl_Engine_nativePause(JNIEnv *env, jclass, jlong h, jstring reason)
{
    as_client(h)->pause(to_std(env, reason));
}

JNIEXPORT void JNICALL Java_com_itsash_tunnl_Engine_nativeResume(JNIEnv *, jclass, jlong h)
{
    as_client(h)->resume();
}

JNIEXPORT void JNICALL Java_com_itsash_tunnl_Engine_nativeReconnect(JNIEnv *, jclass, jlong h, jint seconds)
{
    as_client(h)->reconnect(seconds);
}

// [bytesIn, bytesOut, packetsIn, packetsOut, lastPacketReceivedMs]
JNIEXPORT jlongArray JNICALL Java_com_itsash_tunnl_Engine_nativeStats(JNIEnv *env, jclass, jlong h)
{
    const ClientAPI::TransportStats t = as_client(h)->transport_stats();
    const jlong v[5] = {t.bytesIn, t.bytesOut, t.packetsIn, t.packetsOut,
                        t.lastPacketReceived < 0 ? -1 : static_cast<jlong>(t.lastPacketReceived) * 1000 / 1024};
    jlongArray arr = env->NewLongArray(5);
    env->SetLongArrayRegion(arr, 0, 5, v);
    return arr;
}

JNIEXPORT jstring JNICALL Java_com_itsash_tunnl_Engine_nativeInfo(JNIEnv *env, jclass, jlong h)
{
    const ClientAPI::ConnectionInfo i = as_client(h)->connection_info();
    std::string out;
    out += kv("defined", i.defined);
    out += kv("user", i.user);
    out += kv("serverHost", i.serverHost);
    out += kv("serverPort", i.serverPort);
    out += kv("serverProto", i.serverProto);
    out += kv("serverIp", i.serverIp);
    out += kv("vpnIp4", i.vpnIp4);
    out += kv("vpnIp6", i.vpnIp6);
    out += kv("vpnMtu", i.vpnMtu);
    out += kv("gw4", i.gw4);
    out += kv("gw6", i.gw6);
    out += kv("clientIp", i.clientIp);
    return to_java(env, out);
}

} // extern "C"
