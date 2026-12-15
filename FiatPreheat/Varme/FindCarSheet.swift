import CoreLocation
import MapKit
import SwiftUI

/// Where the car last reported itself: a map that fills the sheet, Update to ask the car again,
/// Directions (Apple Maps, walking) and Flash lights at the bottom.
struct FindCarSheet: View {
    @Environment(CarModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var camera: MapCameraPosition = .automatic
    @State private var showUnlock = false
    @State private var address: String?
    @State private var distance: CLLocationDistance?
    @StateObject private var locator = Locator()

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Find car", title: address ?? model.carName, subtitle: subtitle) { dismiss() }

            ZStack(alignment: .topTrailing) {
                if let location = model.location {
                    Map(position: $camera) {
                        // The walking line only when it's a walk; from far away it's just a line off the map.
                        if let me = locator.location, let distance, distance < 5000 {
                            UserAnnotation()
                            MapPolyline(coordinates: [me.coordinate, location.coordinate]).stroke(V.cool, style: StrokeStyle(lineWidth: 3, dash: [1, 9], dashPhase: 0))
                        }
                        Annotation(model.plate, coordinate: location.coordinate) {
                            Circle().fill(V.text).frame(width: 44, height: 44)
                                .overlay(PhIcon(name: "car", size: 22).foregroundStyle(V.ground))
                        }
                    }
                    .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
                    .mapControls { }
                    .colorScheme(.dark)
                    .id("\(location.latitude),\(location.longitude)")
                    .onAppear { camera = .region(location.region) }
                } else {
                    V.raised
                    Text(model.locationError ?? String(localized: "Loading the last known position…"))
                        .font(V.body).foregroundStyle(V.textMuted).multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity, maxHeight: .infinity).padding(V.gutter)
                }
                LocateButton().padding(12)
            }
            .clipShape(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
            .padding(.horizontal, V.gutter)
            .padding(.top, 16)

            HStack(spacing: 10) {
                VButton(title: "Directions", icon: "navigation-arrow") {
                    if let location = model.location { openURL(location.directionsURL) }
                }
                .disabled(model.location == nil)
                VButton(title: flashing ? LocalizedStringKey("Flashing…") : LocalizedStringKey("Flash lights"), icon: "sun", prominent: false, loading: flashing) {
                    if Unlock.shared.isUnlocked { Task { await model.perform(model.findCommand) } } else { showUnlock = true }
                }
                .disabled(model.isBusy || model.availability(of: model.findCommand) != .available)
            }
            .padding(.horizontal, V.gutter)
            .padding(.vertical, 14)
            .padding(.bottom, 10)
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet()
        .sheet(isPresented: $showUnlock) { UnlockSheet() }
        .task {
            locator.start()
            if let location = model.location { camera = .region(location.region) }
            await model.loadLocation()
            await describe()
        }
        .onChange(of: model.location) { _, location in
            guard let location else { return }
            camera = .region(location.region)
            Task { await describe() }
        }
        .onChange(of: locator.location) { _, _ in updateDistance() }
    }

    private var flashing: Bool { model.isFlashing }

    private var subtitle: String? { model.location.flatMap { FindCarSheet.subtitle($0, distance: distance, useMiles: model.useMiles) } }

    /// How far, how long a walk, how fresh: "1.2 km · 14 min walk · seen 18 minutes ago".
    static func subtitle(_ location: CarLocation, distance: CLLocationDistance?, useMiles: Bool) -> String? {
        var parts: [String] = []
        if let distance {
            if useMiles {
                parts.append(distance < 1609 ? "\(Int(distance * 1.094)) yd" : String(format: distance < 16_090 ? "%.1f mi" : "%.0f mi", distance / 1609))
            } else {
                parts.append(distance < 1000 ? "\(Int(distance)) m" : String(format: distance < 10_000 ? "%.1f km" : "%.0f km", distance / 1000))
            }
            if distance < 5000 { parts.append(String(localized: "\(max(1, Int(distance / 80))) min walk")) }
        }
        if let when = location.updatedAt { parts.append(String(localized: "seen \(when.formatted(.relative(presentation: .named)))")) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func describe() async {
        guard let location = model.location else { return }
        updateDistance()
        if let found = await FindCarSheet.address(of: location) { address = found }
    }

    private func updateDistance() {
        guard let car = model.location, let me = locator.location else { return }
        distance = me.distance(from: CLLocation(latitude: car.latitude, longitude: car.longitude))
    }

    /// The street and number the car stands at, or the town.
    static func address(of location: CarLocation) async -> String? {
        let place = try? await CLGeocoder().reverseGeocodeLocation(CLLocation(latitude: location.latitude, longitude: location.longitude)).first
        guard let place else { return nil }
        return [place.thoroughfare, place.subThoroughfare].compactMap { $0 }.joined(separator: " ").nilIfEmpty ?? place.locality
    }
}

extension CarModel {
    var isFlashing: Bool {
        switch commandState {
        case .sending(.lights), .waitingForCar(.lights), .sending(.hornLights), .waitingForCar(.hornLights): true
        default: false
        }
    }
}

/// Asks the car where it is now.
struct LocateButton: View {
    @Environment(CarModel.self) private var model

    var body: some View {
        Button { Task { await model.perform(.locate) } } label: {
            HStack(spacing: 6) {
                if updating { ProgressView().controlSize(.mini).tint(V.text).frame(width: 14, height: 14) }
                else { PhIcon(name: "arrows-clockwise", size: 14) }
                Text(updating ? LocalizedStringKey("Asking the car…") : LocalizedStringKey("Update")).font(V.label)
            }
            .foregroundStyle(V.text)
            .padding(.horizontal, 12).frame(height: 36)
            .background(Capsule().fill(V.surface.opacity(0.92)))
            .overlay(Capsule().strokeBorder(V.raised, lineWidth: 1))
        }
        .buttonStyle(PressStyle())
        .disabled(model.isBusy || model.availability(of: .locate) != .available)
    }

    private var updating: Bool {
        switch model.commandState {
        case .sending(.locate), .waitingForCar(.locate): true
        default: false
        }
    }
}

/// On a wide screen, Find car on the home map instead of in a sheet over it: where the car is
/// at the top, Directions and Flash lights at the bottom, the map itself between them.
struct FindCarOverlay: View {
    @Environment(CarModel.self) private var model
    @Environment(\.openURL) private var openURL
    let onClose: () -> Void
    @State private var address: String?
    @State private var distance: CLLocationDistance?
    @State private var showUnlock = false
    @StateObject private var locator = Locator()

    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Find car").eyebrowStyle()
                    Text(verbatim: address ?? model.carName).font(V.title).foregroundStyle(V.text)
                        .lineLimit(1).minimumScaleFactor(0.6)
                    if let location = model.location, let subtitle = FindCarSheet.subtitle(location, distance: distance, useMiles: model.useMiles) {
                        Text(verbatim: subtitle).font(V.label).foregroundStyle(V.textMuted)
                    }
                }
                Spacer(minLength: 8)
                VCloseButton(action: onClose)
            }
            .padding(16)
            .background(RoundedRectangle(cornerRadius: V.radiusCard - 6, style: .continuous).fill(V.surface.opacity(0.94)))

            HStack {
                Spacer()
                LocateButton()
            }
            .padding(.top, 10)

            Spacer(minLength: 0)

            HStack(spacing: 10) {
                VButton(title: "Directions", icon: "navigation-arrow") {
                    if let location = model.location { openURL(location.directionsURL) }
                }
                .disabled(model.location == nil)
                VButton(title: model.isFlashing ? LocalizedStringKey("Flashing…") : LocalizedStringKey("Flash lights"), icon: "sun",
                        prominent: false, loading: model.isFlashing) {
                    if Unlock.shared.isUnlocked { Task { await model.perform(model.findCommand) } } else { showUnlock = true }
                }
                .disabled(model.isBusy || model.availability(of: model.findCommand) != .available)
                .background(Capsule().fill(V.surface))
            }
        }
        .padding(12)
        .sheet(isPresented: $showUnlock) { UnlockSheet() }
        .task(id: model.location) {
            locator.start()
            await model.loadLocation()
            updateDistance()
            if let location = model.location { address = await FindCarSheet.address(of: location) }
        }
        .onChange(of: locator.location) { _, _ in updateDistance() }
    }

    private func updateDistance() {
        guard let car = model.location, let me = locator.location else { return }
        distance = me.distance(from: CLLocation(latitude: car.latitude, longitude: car.longitude))
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}

extension CarLocation {
    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: latitude, longitude: longitude) }
    var region: MKCoordinateRegion { MKCoordinateRegion(center: coordinate, latitudinalMeters: 700, longitudinalMeters: 700) }
    /// Apple Maps, walking from wherever the phone is.
    var directionsURL: URL { URL(string: "https://maps.apple.com/?daddr=\(latitude),\(longitude)&dirflg=w")! }
}

/// The phone's position, for the distance line and the route on the map.
final class Locator: NSObject, ObservableObject, CLLocationManagerDelegate {
    @Published var location: CLLocation?
    private let manager = CLLocationManager()

    func start() {
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() } else { manager.requestLocation() }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways { manager.requestLocation() }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) { location = locations.last }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}
