import Combine
import Foundation
import Network
import SwiftUI
import WebKit

@MainActor
struct BrowserView: View {
    let profile: Profile
    let initialIndex: Int
    let proxyPort: Int
    let onClose: () -> Void
    let onAdd: (Site) async throws -> Void
    let onTitle: (UUID, String) -> Void

    @StateObject private var browser = BrowserSession()
    @State private var editing = false
    @State private var address = ""
    @State private var submitted = false
    @State private var newName = ""
    @State private var adding = false

    init(profile: Profile, initialIndex: Int, proxyPort: Int,
         onClose: @escaping () -> Void, onAdd: @escaping (Site) async throws -> Void,
         onTitle: @escaping (UUID, String) -> Void) {
        self.profile = profile
        self.initialIndex = initialIndex
        self.proxyPort = proxyPort
        self.onClose = onClose
        self.onAdd = onAdd
        self.onTitle = onTitle
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            ProgressView(value: browser.progress)
                .progressViewStyle(.linear)
                .opacity(browser.progress > 0 && browser.progress < 1 ? 1 : 0)

            ZStack {
                if let webView = browser.webView {
                    BrowserPage(webView: webView)
                }
                if let message = browser.failure {
                    ContentUnavailableView {
                        Label("网页无法打开", systemImage: "network.slash")
                    } description: {
                        Text(message)
                    } actions: {
                        if browser.webView != nil {
                            Button("重试", action: browser.refresh).buttonStyle(.borderedProminent)
                        }
                    }
                    .background(Color(uiColor: .systemBackground))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let hint = browser.resource {
                HStack {
                    Text("网页资源需要端口 \(String(hint.site.port))")
                        .font(.subheadline)
                    Spacer()
                    Button("添加端口") { browser.pending = hint }
                        .buttonStyle(.borderedProminent)
                        .disabled(adding)
                    Button { browser.resource = nil } label: {
                        Image(systemName: "xmark").frame(width: 34, height: 38)
                    }
                    .accessibilityLabel("忽略此端口")
                }
                .padding(.horizontal)
                .padding(.vertical, 6)
                .background(.teal.opacity(0.09))
            }
            Divider()
            controls
        }
        .background(.regularMaterial)
        .tint(.teal)
        .onAppear {
            browser.start(sites: profile.sites, index: initialIndex, port: proxyPort, onTitle: onTitle)
        }
        .onChange(of: profile.sites) { _, sites in browser.sites = sites }
        .onChange(of: proxyPort) { _, port in
            browser.close()
            browser.start(sites: profile.sites, index: initialIndex, port: port, onTitle: onTitle)
        }
        .onDisappear { browser.close() }
        .sheet(isPresented: $editing, onDismiss: {
            if submitted { browser.open(address) }
            address = ""
            submitted = false
        }) {
            addressEditor
        }
        .alert("添加端口映射？", isPresented: Binding(
            get: { browser.pending != nil },
            set: { if !$0 { browser.pending = nil } }
        ), presenting: browser.pending) { request in
            TextField("站点名（留空使用网页标题）", text: $newName)
            Button("取消", role: .cancel) { newName = "" }
            Button(request.isResource ? "添加并刷新" : "添加并打开") {
                var site = request.site
                site.name = newName.trimmingCharacters(in: .whitespacesAndNewlines)
                newName = ""
                adding = true
                Task { @MainActor in
                    defer { adding = false }
                    do {
                        try site.validate()
                        try await onAdd(site)
                        browser.openAdded(site, request: request)
                    } catch {
                        browser.notice = error.localizedDescription
                    }
                }
            }
        } message: { request in
            Text("将通过「\(profile.name)」访问\n\(request.origin)\n自动分配本地端口。查询参数和片段不会保存。")
        }
        .alert("无法打开", isPresented: Binding(
            get: { browser.notice != nil },
            set: { if !$0 { browser.notice = nil } }
        )) {
            Button("好", role: .cancel) {}
        } message: {
            Text(browser.notice ?? "")
        }
    }

    private var addressEditor: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("网址或端口", text: $address)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.go)
                        .onSubmit { submitAddress() }
                } footer: {
                    Text("输入完整网址，或用 8080、8080/docs、/docs 访问当前主机。")
                }
            }
            .navigationTitle("打开地址")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { editing = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("打开", action: submitAddress).disabled(address.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func submitAddress() {
        submitted = true
        editing = false
    }

    private var header: some View {
        HStack(spacing: 4) {
            Button(action: onClose) {
                Image(systemName: "xmark").frame(width: 44, height: 44)
            }
            .accessibilityLabel("关闭网页")
            Button {
                address = browser.address
                editing = true
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: browser.current?.https == true ? "lock.fill" : "globe")
                    VStack(alignment: .leading, spacing: 2) {
                        Text(browser.current?.displayName ?? profile.name)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                        Text(browser.address)
                            .font(.caption.monospaced())
                            .foregroundStyle(.secondary)
                    }
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "pencil").font(.footnote)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(.teal.opacity(0.1), in: RoundedRectangle(cornerRadius: 14))
            }
            .accessibilityHint("编辑网址或输入端口")
            .disabled(adding || browser.webView == nil)
            if adding {
                ProgressView().frame(width: 44, height: 44)
            } else {
                Button(action: browser.refresh) {
                    Image(systemName: "arrow.clockwise").frame(width: 44, height: 44)
                }
                .accessibilityLabel("刷新网页")
                .disabled(browser.webView == nil)
            }
        }
        .padding(6)
    }

    private var controls: some View {
        HStack(spacing: 14) {
            Button { browser.webView?.goBack() } label: {
                Image(systemName: "chevron.backward").frame(width: 44, height: 44)
            }
            .disabled(!browser.canGoBack)
            .accessibilityLabel("后退")
            Button { browser.webView?.goForward() } label: {
                Image(systemName: "chevron.forward").frame(width: 44, height: 44)
            }
            .disabled(!browser.canGoForward)
            .accessibilityLabel("前进")
            Spacer()
            Menu {
                ForEach(browser.sites) { site in
                    Button { browser.select(site) } label: {
                        Label(site.displayName, systemImage: site.id == browser.current?.id ? "checkmark" : "globe")
                        Text("\(site.host):\(String(site.port))")
                    }
                }
            } label: {
                Label("切换站点", systemImage: "square.grid.2x2")
                    .font(.subheadline.weight(.semibold))
                    .padding(.horizontal, 14)
                    .frame(minHeight: 38)
                    .background(.mint.opacity(0.15), in: Capsule())
            }
        }
        .disabled(adding || browser.webView == nil)
        .padding(.horizontal, 16)
        .padding(.vertical, 5)
    }
}

private struct BrowserPage: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

/// The original URL lives only in memory for a single navigation.
private struct NewDestination {
    let site: Site
    let url: URL
    let origin: String
    let isResource: Bool

    init?(_ url: URL, isResource: Bool = false) {
        guard let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host.flatMap(LanternHost.canonical), url.user == nil, url.password == nil,
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        let tls = scheme == "https"
        let port = url.port ?? (tls ? 443 : 80)
        let path = parts.percentEncodedPath
        let site = Site(host: host, port: port, https: tls, path: path.isEmpty ? "/" : path)
        guard (try? site.validate()) != nil, site.matches(url) else { return nil }
        self.site = site
        self.url = url
        self.isResource = isResource
        let authority = host.contains(":") ? "[\(host)]" : host
        origin = "\(scheme)://\(authority):\(port)"
    }

    static func resolve(_ input: String, from current: Site) -> URL? {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !text.contains("\\"), !text.hasPrefix("//"),
              let home = current.url, let base = NewDestination(home) else { return nil }
        let value: String
        if text.hasPrefix("/") {
            value = base.origin + text
        } else if text.range(of: #"^[0-9]{1,5}([/?#]|$)"#, options: .regularExpression) != nil,
                  let separator = base.origin.lastIndex(of: ":") {
            value = String(base.origin[...separator]) + text
        } else if text.range(of: #"^(?:[a-zA-Z0-9.-]+|\[[a-fA-F0-9:.]+\]):[0-9]+([/?#]|$)"#,
                             options: .regularExpression) != nil {
            value = (current.https ? "https://" : "http://") + text
        } else {
            value = text
        }
        return URL(string: value)
    }
}

/// Watch failed DOM resource loads in an isolated content world. The page has
/// no bridge to Swift and the observer sends only an origin, never a URL path.
@MainActor
private final class ResourceObserver: NSObject, WKScriptMessageHandler {
    weak var session: BrowserSession?

    func attach(to controller: WKUserContentController) {
        let script = """
        (() => {
          const reported = new Set();
          window.addEventListener('error', event => {
            if (!event.isTrusted || reported.size >= 16) return;
            const target = event.target;
            if (!(target instanceof Element)) return;
            const address = target.currentSrc || target.src || target.href;
            if (typeof address !== 'string' || !address) return;
            try {
              const url = new URL(address, document.baseURI);
              if (!['http:', 'https:'].includes(url.protocol) || url.hostname !== location.hostname ||
                  url.port === location.port || reported.has(url.origin)) return;
              reported.add(url.origin);
              window.webkit.messageHandlers.failedOrigin.postMessage(url.origin);
            } catch {}
          }, true);
        })();
        """
        controller.add(self, contentWorld: .defaultClient, name: "failedOrigin")
        controller.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart,
                                              forMainFrameOnly: true, in: .defaultClient))
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, let source = message.frameInfo.request.url,
              let address = message.body as? String, let url = URL(string: address) else { return }
        session?.suggestResource(url, source: source)
    }
}

@MainActor
private final class BrowserSession: NSObject, ObservableObject, WKNavigationDelegate {
    @Published private(set) var webView: WKWebView?
    @Published var sites: [Site] = []
    @Published var pending: NewDestination?
    @Published var resource: NewDestination?
    @Published var notice: String?
    @Published private(set) var failure: String?
    @Published private(set) var progress: Double = 0
    @Published private(set) var canGoBack = false
    @Published private(set) var canGoForward = false
    @Published private var selected: UUID?
    @Published private var page: URL?
    private var subscriptions = Set<AnyCancellable>()
    private var onTitle: ((UUID, String) -> Void)?
    private var successfulSite: UUID?
    private var finished = false

    var current: Site? { sites.first { $0.id == selected } }

    var address: String {
        guard let url = page ?? current?.url,
              var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return "" }
        parts.query = nil
        parts.fragment = nil
        return parts.string ?? ""
    }

    func start(sites: [Site], index: Int, port: Int, onTitle: @escaping (UUID, String) -> Void) {
        guard webView == nil else { return }
        guard sites.indices.contains(index), (1...65535).contains(port),
              let proxyPort = NWEndpoint.Port(String(port)) else {
            failure = "隧道或站点配置无效，请重新连接。"
            return
        }
        self.sites = sites
        self.onTitle = onTitle
        let endpoint = NWEndpoint.hostPort(host: "127.0.0.1", port: proxyPort)
        var proxy = ProxyConfiguration(socksv5Proxy: endpoint)
        proxy.allowFailover = false
        let store = WKWebsiteDataStore.nonPersistent()
        store.proxyConfigurations = [proxy]
        let config = WKWebViewConfiguration()
        config.websiteDataStore = store
        let observer = ResourceObserver()
        observer.session = self
        observer.attach(to: config.userContentController)
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = self
        web.allowsBackForwardNavigationGestures = true
        web.allowsLinkPreview = false
        web.publisher(for: \.estimatedProgress).sink { [weak self] in
            self?.progress = $0
        }.store(in: &subscriptions)
        web.publisher(for: \.canGoBack).sink { [weak self] in
            self?.canGoBack = $0
        }.store(in: &subscriptions)
        web.publisher(for: \.canGoForward).sink { [weak self] in
            self?.canGoForward = $0
        }.store(in: &subscriptions)
        web.publisher(for: \.url).compactMap { $0 }.sink { [weak self] url in
            self?.show(url)
        }.store(in: &subscriptions)
        web.publisher(for: \.title).sink { [weak self] _ in
            self?.useTitle()
        }.store(in: &subscriptions)
        webView = web
        select(sites[index])
    }

    func close() {
        subscriptions.removeAll()
        webView?.navigationDelegate = nil
        webView?.stopLoading()
        webView = nil
        pending = nil
        resource = nil
        page = nil
        selected = nil
        successfulSite = nil
        finished = false
        onTitle = nil
    }

    func select(_ site: Site) {
        guard let url = site.url else { return }
        selected = site.id
        load(url)
    }

    func open(_ input: String) {
        guard let current, let url = NewDestination.resolve(input, from: current),
              let destination = NewDestination(url) else {
            notice = "请输入有效的 HTTP 或 HTTPS 地址、端口或站内路径。"
            return
        }
        if match(url) != nil { load(url) } else { pending = destination }
    }

    func suggestResource(_ url: URL, source: URL) {
        guard resource == nil, let current, current.matches(source),
              let target = NewDestination(url, isResource: true),
              LanternHost.canonical(current.host) == target.site.host,
              !sites.contains(where: {
                  LanternHost.canonical($0.host) == target.site.host && $0.port == target.site.port
              }) else { return }
        resource = target
    }

    func openAdded(_ site: Site, request: NewDestination) {
        guard webView != nil, site.matches(request.url) else { return }
        // The parent can publish its updated profile after the asynchronous add succeeds.
        if !sites.contains(where: { $0.id == site.id }) { sites.append(site) }
        if request.isResource {
            resource = nil
            refresh()
            return
        }
        selected = site.id
        load(request.url)
    }

    func refresh() {
        if failure != nil, let url = page ?? current?.url {
            load(url)
        } else {
            webView?.reload()
        }
    }

    private func load(_ url: URL) {
        guard match(url) != nil else { return }
        failure = nil
        finished = false
        successfulSite = nil
        show(url)
        webView?.load(URLRequest(url: url))
    }

    private func match(_ url: URL) -> Site? {
        if let current, current.matches(url) { return current }
        return sites.first { $0.matches(url) }
    }

    private func show(_ url: URL) {
        guard let site = match(url) else { return }
        selected = site.id
        page = url
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard let url = action.request.url else { return .cancel }
        let main = action.targetFrame?.isMainFrame ?? true
        let userLink = action.navigationType == .linkActivated && action.request.httpMethod == "GET"
        guard match(url) != nil else {
            if main, userLink, pending == nil, let destination = NewDestination(url) {
                pending = destination
            }
            return .cancel
        }
        if action.targetFrame == nil {
            if userLink { load(url) }
            return .cancel
        }
        return .allow
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        guard let http = response.response as? HTTPURLResponse, let url = http.url,
              let site = match(url), response.canShowMIMEType else { return .cancel }
        if response.isForMainFrame {
            successfulSite = (200..<300).contains(http.statusCode) ? site.id : nil
        }
        return .allow
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        resource = nil
        finished = false
        successfulSite = nil
        failure = nil
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        finished = true
        useTitle()
    }

    private func useTitle() {
        guard finished, let id = successfulSite, let url = webView?.url,
              let title = webView?.title, let index = sites.firstIndex(where: { $0.id == id }),
              sites[index].matches(url), sites[index].name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return }
        var site = sites[index]
        site.nameFromTitle(title)
        guard !site.name.isEmpty else { return }
        sites[index] = site
        onTitle?(id, site.name)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        fail(error)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        fail(error)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        finished = false
        failure = "网页进程已停止，请重新加载。"
    }

    private func fail(_ error: Error) {
        let item = error as NSError
        if item.domain == NSURLErrorDomain && item.code == NSURLErrorCancelled { return }
        finished = false
        successfulSite = nil
        failure = "请检查 SSH 隧道、目标服务与证书。\n\(error.localizedDescription)"
    }
}
