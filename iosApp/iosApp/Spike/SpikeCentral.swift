import CoreBluetooth
import Foundation
import os

/// Phase 0 iOS spike: pairs with the watch, opts into ANCS sharing, and keeps the link up
/// (state restoration + pending/auto reconnect + retrieve-by-identifier). PLAN.md §1.2 / §1.4.
final class SpikeCentral: NSObject, ObservableObject {
    static let shared = SpikeCentral()

    static let tetherService = CBUUID(string: "7b370001-ef2c-4062-9356-81a06ec80dc8")
    static let tetherInfo = CBUUID(string: "7b370002-ef2c-4062-9356-81a06ec80dc8")

    private static let restoreId = "tether.central"
    private static let savedIdKey = "tether.peripheralId"

    @Published private(set) var status = "starting"
    @Published private(set) var lines: [String] = []

    private let logger = Logger(subsystem: "com.example.treaty.tether", category: "spike")
    private let logFile: URL = {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("spike-log.txt")
    }()
    private let timeFmt: DateFormatter = {
        let f = DateFormatter(); f.dateFormat = "MM-dd HH:mm:ss"; return f
    }()

    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?

    private var connectOptions: [String: Any] {
        [
            CBConnectPeripheralOptionRequiresANCS: true,        // iOS asks to share notifications
            CBConnectPeripheralOptionEnableAutoReconnect: true, // iOS 17+: system re-establishes the link
        ]
    }

    override init() {
        super.init()
        if let old = try? String(contentsOf: logFile, encoding: .utf8) {
            lines = Array(old.split(separator: "\n").map(String.init).suffix(200).reversed())
        }
    }

    /// Must be called from application(_:didFinishLaunchingWithOptions:) so restoration works.
    func start() {
        guard central == nil else { return }
        log("app launch → creating central")
        central = CBCentralManager(
            delegate: self,
            queue: .main,
            options: [
                CBCentralManagerOptionRestoreIdentifierKey: Self.restoreId,
                CBCentralManagerOptionShowPowerAlertKey: true,
            ]
        )
    }

    func note(_ msg: String) { log(msg) }

    /// Debug: forget the saved watch and scan again (re-pair flow, R11).
    func forgetAndRescan() {
        UserDefaults.standard.removeObject(forKey: Self.savedIdKey)
        if let p = peripheral { central?.cancelPeripheralConnection(p) }
        peripheral = nil
        log("forgot saved peripheral; scanning")
        scan()
    }

    /// Debug: simulate a system termination (SIGKILL keeps state restoration enabled, unlike a swipe-up).
    func simulateSystemKill() {
        log("simulating system kill")
        kill(getpid(), SIGKILL)
    }

    // MARK: - connection management

    private func reconnect() {
        guard let central, central.state == .poweredOn else { return }
        if let p = peripheral {
            if p.state == .disconnected { connect(p) }
            return
        }
        if let idString = UserDefaults.standard.string(forKey: Self.savedIdKey),
           let id = UUID(uuidString: idString),
           let p = central.retrievePeripherals(withIdentifiers: [id]).first {
            log("retrieved saved peripheral \(id.uuidString.prefix(8))")
            connect(p)
            return
        }
        if let p = central.retrieveConnectedPeripherals(withServices: [Self.tetherService]).first {
            log("found already-connected watch")
            connect(p)
            return
        }
        scan()
    }

    private func scan() {
        guard let central, central.state == .poweredOn else { return }
        setStatus("scanning")
        central.scanForPeripherals(withServices: [Self.tetherService], options: nil)
    }

    private func connect(_ p: CBPeripheral) {
        peripheral = p
        p.delegate = self
        UserDefaults.standard.set(p.identifier.uuidString, forKey: Self.savedIdKey)
        setStatus("connecting (pending until in range)")
        central?.connect(p, options: connectOptions)
    }

    // MARK: - logging

    private func setStatus(_ s: String) {
        status = s
        log("status: \(s)")
    }

    private func log(_ msg: String) {
        logger.info("\(msg, privacy: .public)")
        let line = "\(timeFmt.string(from: Date())) \(msg)"
        DispatchQueue.main.async {
            self.lines.insert(line, at: 0)
            if self.lines.count > 200 { self.lines.removeLast(self.lines.count - 200) }
        }
        if let data = (line + "\n").data(using: .utf8) {
            if let h = try? FileHandle(forWritingTo: logFile) {
                h.seekToEndOfFile(); h.write(data); try? h.close()
            } else {
                try? data.write(to: logFile)
            }
        }
    }
}

// MARK: - CBCentralManagerDelegate

extension SpikeCentral: CBCentralManagerDelegate {
    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        let restored = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []
        log("willRestoreState: \(restored.count) peripheral(s)")
        if let p = restored.first {
            peripheral = p
            p.delegate = self
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        log("central state: \(central.state.rawValue) (5 = poweredOn)")
        guard central.state == .poweredOn else { setStatus("bluetooth not ready"); return }
        central.registerForConnectionEvents(options: [.serviceUUIDs: [Self.tetherService]])
        reconnect()
    }

    func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        log("discovered \(p.identifier.uuidString.prefix(8)) rssi=\(RSSI) adv=\(advertisementData.keys.sorted())")
        central.stopScan()
        connect(p)
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        setStatus("connected")
        p.discoverServices([Self.tetherService])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        log("failed to connect: \(error?.localizedDescription ?? "-")")
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { self.connect(p) }
    }

    // iOS 17+ variant; replaces didDisconnectPeripheral(_:error:)
    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral,
                        timestamp: CFAbsoluteTime, isReconnecting: Bool, error: Error?) {
        log("disconnected (reconnecting by system: \(isReconnecting)) \(error?.localizedDescription ?? "")")
        if isReconnecting {
            setStatus("disconnected – iOS auto-reconnecting")
        } else {
            connect(p) // pending connect: completes whenever the watch advertises again
        }
    }

    func centralManager(_ central: CBCentralManager, connectionEventDidOccur event: CBConnectionEvent,
                        for p: CBPeripheral) {
        log("connection event: \(event == .peerConnected ? "peerConnected" : "peerDisconnected")")
    }

    func centralManager(_ central: CBCentralManager, didUpdateANCSAuthorizationFor p: CBPeripheral) {
        log("ANCS authorized: \(p.ancsAuthorized)")
    }
}

// MARK: - CBPeripheralDelegate

extension SpikeCentral: CBPeripheralDelegate {
    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let svc = p.services?.first(where: { $0.uuid == Self.tetherService }) else {
            log("Tether service missing: \(error?.localizedDescription ?? "-")"); return
        }
        p.discoverCharacteristics([Self.tetherInfo], for: svc)
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor svc: CBService, error: Error?) {
        guard let c = svc.characteristics?.first(where: { $0.uuid == Self.tetherInfo }) else { return }
        log("reading Info (encrypted → triggers pairing if needed)")
        p.readValue(for: c)
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        if let error { log("Info read error: \(error.localizedDescription)"); return }
        let hex = (c.value ?? Data()).map { String(format: "%02x", $0) }.joined(separator: " ")
        log("Info = [\(hex)] (link encrypted, ANCS authorized: \(p.ancsAuthorized))")
        setStatus("paired & connected")
    }
}
