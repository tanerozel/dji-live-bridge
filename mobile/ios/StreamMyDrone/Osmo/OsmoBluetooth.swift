import CoreBluetooth
import Foundation

struct OsmoFound: Identifiable, Equatable {
    let id: UUID
    let name: String
    let model: OsmoModel
}

enum OsmoBluetoothEvent: Equatable {
    case off, denied, unsupported
    case found(OsmoFound)
    /// Connected, and messages go both ways.
    case ready
    case received(OsmoMessage)
    case disconnected
}

/// The Bluetooth side of a camera, so tests and the demo can stand in for a real one.
@MainActor
protocol OsmoBluetooth: AnyObject {
    var onEvent: ((OsmoBluetoothEvent) -> Void)? { get set }
    /// The longest message one write takes.
    var maxMessage: Int { get }
    func scan()
    func stopScan()
    func connect(_ camera: OsmoFound)
    func send(_ message: OsmoMessage)
    func disconnect()
}

/// iOS asks for the Bluetooth permission the first time `scan` or `connect` runs, not before.
@MainActor
final class OsmoCoreBluetooth: NSObject, OsmoBluetooth {
    var onEvent: ((OsmoBluetoothEvent) -> Void)?

    private static let notifyId = CBUUID(string: "FFF4")
    private static let writeId = CBUUID(string: "FFF5")

    private var central: CBCentralManager?
    private var scanning = false
    /// The camera to connect to, while it is wanted.
    private var wanted: OsmoFound?
    private var peripheral: CBPeripheral?
    private var writer: CBCharacteristic?
    private var notifying = false
    private var announcedReady = false
    private var readers: [CBUUID: OsmoFrameReader] = [:]

    var maxMessage: Int { peripheral?.maximumWriteValueLength(for: .withoutResponse) ?? 182 }

    func scan() {
        scanning = true
        run()
    }

    func stopScan() {
        scanning = false
        if wanted == nil || peripheral != nil, central?.state == .poweredOn { central?.stopScan() }
    }

    func connect(_ camera: OsmoFound) {
        dropPeripheral()
        wanted = camera
        run()
    }

    func disconnect() {
        wanted = nil
        dropPeripheral()
        if !scanning, central?.state == .poweredOn { central?.stopScan() }
    }

    func send(_ message: OsmoMessage) {
        guard let peripheral, let writer else { return }
        peripheral.writeValue(message.encoded(), for: writer, type: .withoutResponse)
    }

    private func run() {
        guard let central else {
            central = CBCentralManager(delegate: self, queue: .main)
            return
        }
        switch central.state {
        case .poweredOn: work(central)
        case .poweredOff: onEvent?(.off)
        case .unauthorized: onEvent?(.denied)
        case .unsupported: onEvent?(.unsupported)
        default: break
        }
    }

    private func work(_ central: CBCentralManager) {
        if let wanted, peripheral == nil, let known = central.retrievePeripherals(withIdentifiers: [wanted.id]).first {
            open(known, central)
        }
        // A camera iOS no longer knows by its number is looked for by what it says about itself.
        if scanning || (wanted != nil && peripheral == nil) {
            central.scanForPeripherals(withServices: nil)
        }
    }

    private func open(_ found: CBPeripheral, _ central: CBCentralManager) {
        peripheral = found
        found.delegate = self
        central.connect(found)
    }

    private func dropPeripheral() {
        if let peripheral {
            peripheral.delegate = nil
            if central?.state == .poweredOn { central?.cancelPeripheralConnection(peripheral) }
        }
        peripheral = nil
        writer = nil
        notifying = false
        announcedReady = false
        readers.removeAll()
    }

    private func announceWhenReady() {
        guard notifying, writer != nil, !announcedReady else { return }
        announcedReady = true
        onEvent?(.ready)
    }
}

extension OsmoCoreBluetooth: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard scanning || wanted != nil else { return }
        if central.state != .poweredOn { dropPeripheral() }
        run()
    }

    func centralManager(_ central: CBCentralManager, didDiscover found: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        guard let data = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data,
              let model = OsmoModel.fromAdvertisement(data) else { return }
        let name = found.name ?? advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? ""
        let camera = OsmoFound(id: found.identifier, name: name, model: model)
        if scanning { onEvent?(.found(camera)) }
        if let wanted, peripheral == nil,
           camera.id == wanted.id || (!name.isEmpty && name == wanted.name && model == wanted.model) {
            if !scanning { central.stopScan() }
            open(found, central)
        }
    }

    func centralManager(_: CBCentralManager, didConnect connected: CBPeripheral) {
        guard connected === peripheral else { return }
        connected.discoverServices(nil)
    }

    func centralManager(_: CBCentralManager, didFailToConnect failed: CBPeripheral, error _: Error?) {
        ended(failed)
    }

    func centralManager(_: CBCentralManager, didDisconnectPeripheral ended: CBPeripheral, error _: Error?) {
        self.ended(ended)
    }

    private func ended(_ which: CBPeripheral) {
        guard which === peripheral else { return }
        wanted = nil
        dropPeripheral()
        onEvent?(.disconnected)
    }
}

extension OsmoCoreBluetooth: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices _: Error?) {
        for service in peripheral.services ?? [] { peripheral.discoverCharacteristics(nil, for: service) }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error _: Error?) {
        for characteristic in service.characteristics ?? [] {
            if characteristic.uuid == Self.writeId { writer = characteristic }
            peripheral.setNotifyValue(true, for: characteristic)
        }
        announceWhenReady()
    }

    func peripheral(_: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error _: Error?) {
        guard characteristic.uuid == Self.notifyId else { return }
        notifying = true
        announceWhenReady()
    }

    func peripheral(_: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error _: Error?) {
        guard let value = characteristic.value else { return }
        let messages = readers[characteristic.uuid, default: OsmoFrameReader()].read(value)
        for message in messages { onEvent?(.received(message)) }
    }
}
