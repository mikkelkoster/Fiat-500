import MapKit
import SwiftUI

/// Where to, and what's left when you get there: search for a place, see the charge the car should
/// arrive with, then Start trip opens the route in the owner's maps app while the arrival charge
/// follows along on the Lock Screen and in CarPlay.
struct WhereToSheet: View {
    @Environment(CarModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var search = PlaceSearch()
    @State private var query = ""
    @State private var destination: MKMapItem?
    @State private var route: MKRoute?
    @State private var routing = false
    @State private var routeError: String?
    @AppStorage("navApp") private var navAppRaw = NavApp.apple.rawValue
    @FocusState private var searching: Bool
    private var tracker: TripTracker { .shared }

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Trip", title: title, subtitle: subtitle) { dismiss() }
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 14) {
                    if tracker.isActive, destination == nil {
                        activeTrip
                    } else if let destination {
                        planned(destination)
                    } else {
                        searchField
                        suggestions
                    }
                }
                .padding(.horizontal, V.gutter)
                .padding(.top, 20)
                .padding(.bottom, 32)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet()
        .onAppear {
            if let car = model.location?.coordinate { search.near(car) }
            if let demo = Demo.destination {
                Task {
                    let request = MKLocalSearch.Request()
                    request.naturalLanguageQuery = demo
                    if let item = try? await MKLocalSearch(request: request).start().mapItems.first { choose(item) }
                }
            } else if !tracker.isActive {
                searching = true
            }
        }
        .onChange(of: query) { _, text in search.query = text }
    }

    private var title: String {
        if let destination { return destination.name ?? "Destination" }
        if tracker.isActive, let plan = tracker.plan { return plan.name }
        return "Where to?"
    }

    private var subtitle: String? {
        if destination == nil, tracker.isActive { return "Under way · \(model.carName)" }
        return nil
    }

    // MARK: Search

    private var searchField: some View {
        HStack(spacing: 10) {
            PhIcon(name: "map-pin", size: 18).foregroundStyle(V.textMuted)
            TextField("", text: $query, prompt: Text("Search for a place or address").foregroundStyle(V.textFaint))
                .font(V.body).foregroundStyle(V.text)
                .focused($searching)
                .submitLabel(.search)
                .autocorrectionDisabled()
                .onSubmit { if let first = search.results.first { pick(first) } }
            if !query.isEmpty {
                Button { query = "" } label: { PhIcon(name: "x", size: 14).foregroundStyle(V.textMuted) }
                    .buttonStyle(.plain).accessibilityLabel("Clear")
            }
        }
        .padding(.horizontal, 16)
        .frame(height: 52)
        .background(Capsule().fill(V.raised))
    }

    private struct Row: Identifiable {
        let id: Int
        let title: String
        let subtitle: String
        let pick: () -> Void
    }

    private func suggestionRows() -> [Row] {
        if query.isEmpty {
            return RecentPlaces.load().enumerated().map { i, place in
                Row(id: i, title: place.name, subtitle: place.subtitle) { choose(place.mapItem) }
            }
        }
        return search.results.prefix(8).enumerated().map { i, result in
            Row(id: i, title: result.title, subtitle: result.subtitle) { pick(result) }
        }
    }

    private var suggestions: some View {
        let rows = suggestionRows()
        return VStack(alignment: .leading, spacing: 14) {
            if query.isEmpty, !rows.isEmpty { Text("Recent").eyebrowStyle().padding(.top, 6) }
            if !rows.isEmpty {
                VStack(spacing: 0) {
                    ForEach(rows) { row in
                        if row.id > 0 { Divider().overlay(V.outline).padding(.leading, 50) }
                        suggestionButton(row)
                    }
                }
                .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
            } else if query.isEmpty {
                Text("See how much charge you'll have when you get there. Klar works it out from your car's own range, and keeps it up to date on the Lock Screen and in CarPlay while you drive.")
                    .font(V.body).foregroundStyle(V.textMuted).padding(.top, 4)
            }
        }
    }

    private func suggestionButton(_ row: Row) -> some View {
        Button(action: row.pick) {
            HStack(spacing: 14) {
                PhIcon(name: "map-pin", size: 18).foregroundStyle(V.textMuted).frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.title).font(V.body).foregroundStyle(V.text).lineLimit(1)
                    if !row.subtitle.isEmpty {
                        Text(row.subtitle).font(V.label).foregroundStyle(V.textMuted).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14).padding(.vertical, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func pick(_ completion: MKLocalSearchCompletion) {
        searching = false
        routing = true
        Task {
            let item = try? await MKLocalSearch(request: MKLocalSearch.Request(completion: completion)).start().mapItems.first
            if let item { choose(item) } else { routing = false; routeError = "Couldn't find that place." }
        }
    }

    private func choose(_ item: MKMapItem) {
        searching = false
        destination = item
        route = nil
        routeError = nil
        routing = true
        RecentPlaces.add(item)
        Task {
            let request = MKDirections.Request()
            // From the car, where it's parked: the trip starts there, wherever the phone is now.
            request.source = model.location.map { MKMapItem(placemark: MKPlacemark(coordinate: $0.coordinate)) } ?? .forCurrentLocation()
            request.destination = item
            request.transportType = .automobile
            do {
                route = try await MKDirections(request: request).calculate().routes.first
                if route == nil { routeError = "Apple Maps has no driving route there." }
                // Screenshots and checks: -demoStartTrip YES starts it as if tapped (no maps app opens).
                if route != nil, Demo.isActive, UserDefaults.standard.bool(forKey: "demoStartTrip") {
                    tracker.start(to: item, route: route, model: model)
                }
            } catch {
                routeError = "Apple Maps has no driving route there."
            }
            routing = false
        }
    }

    // MARK: The estimate

    @ViewBuilder private func planned(_ item: MKMapItem) -> some View {
        if routing {
            HStack { Spacer(); ProgressView().tint(V.text); Spacer() }.padding(.vertical, 60)
        } else if let plan = currentPlan {
            estimateCard(plan.estimate, now: plan.soc, distanceKm: plan.distanceKm, time: plan.time)
            navAppPicker
            VButton(title: "Start trip", icon: "navigation-arrow", glass: true) { start(item) }
                .padding(.top, 6)
            Text("Opens the route in \(navApp.name). Klar follows the trip and shows the arrival charge on the Lock Screen and in CarPlay. It stops when you arrive.")
                .font(V.label).foregroundStyle(V.textMuted)
            Button("Somewhere else") { destination = nil; route = nil; query = ""; searching = true }
                .font(V.label).foregroundStyle(V.text).padding(.top, 4)
        } else {
            Text(routeError ?? (model.status?.stateOfCharge == nil
                                ? "Klar needs the car's battery level first. Pull down on the home screen to refresh."
                                : "Klar needs the car's range to work this out."))
                .font(V.body).foregroundStyle(V.textMuted)
            Button("Somewhere else") { destination = nil; route = nil; query = ""; searching = true }
                .font(V.label).foregroundStyle(V.text)
        }
    }

    private struct Planned {
        let estimate: ArrivalEstimate
        let soc: Double
        let distanceKm: Double
        let time: TimeInterval
    }

    /// The route Apple found, and what the car should arrive with on it.
    private var currentPlan: Planned? {
        guard let route, let soc = model.status?.stateOfCharge,
              let perPercent = ArrivalEstimate.kmPerPercent(stateOfCharge: soc, rangeKm: model.rangeKm, bestFullRangeKm: model.bestFullRangeKm)
        else { return nil }
        let km = route.distance / 1000
        let average = route.expectedTravelTime > 0 ? route.distance / route.expectedTravelTime * 3.6 : nil
        let estimate = ArrivalEstimate.estimate(stateOfCharge: soc, kmPerPercent: perPercent, distanceKm: km, averageKmh: average)
        return Planned(estimate: estimate, soc: soc, distanceKm: km, time: route.expectedTravelTime)
    }

    private func estimateCard(_ estimate: ArrivalEstimate, now: Double, distanceKm: Double, time: TimeInterval) -> some View {
        let r = estimate.rounded
        let short = estimate.kmShort != nil
        let color = short ? V.danger : V.batteryColor(estimate.percent)
        return VCard(fill: V.raised) {
            VStack(alignment: .leading, spacing: 12) {
                Text(short ? "Not enough charge" : "Arrive with about").eyebrowStyle()
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    Text(short ? "0" : "\(r.arrival)").font(V.sora(64, .ultraLight)).tracking(-2).foregroundStyle(color)
                    Text("%").font(V.sora(20)).foregroundStyle(V.textMuted)
                    Spacer()
                    VStack(alignment: .trailing, spacing: 2) {
                        Text(distanceText(distanceKm)).font(V.sora(17, .semibold)).foregroundStyle(V.text)
                        Text(Duration.seconds(time).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated)))
                            .font(V.label).foregroundStyle(V.textMuted)
                    }
                }
                ChargeBar(now: now, arrival: max(0, estimate.percent), color: color)
                Text(note(estimate, now: now))
                    .font(V.label).foregroundStyle(short || estimate.percent < 10 ? color : V.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func note(_ estimate: ArrivalEstimate, now: Double) -> String {
        let r = estimate.rounded
        if let short = estimate.kmShort {
            return "The battery runs out about \(distanceText(short)) before you get there. Charge on the way."
        }
        let band = r.low == r.high ? "\(r.arrival) %" : "\(r.low)–\(r.high) %"
        let base = "Between \(band), from \(Int(now)) % now. Worked out from the car's own range; cold, wind, hills and speed change it."
        return estimate.percent < 10 ? "Tight: under 10 % when you arrive. " + base : base
    }

    private func distanceText(_ km: Double) -> String {
        let value = model.useMiles ? km / 1.609 : km
        let unit = model.useMiles ? "mi" : "km"
        return value < 10 ? String(format: "%.1f \(unit)", value) : "\(Int(value.rounded())) \(unit)"
    }

    // MARK: Which maps app

    private var navApp: NavApp { NavApp(rawValue: navAppRaw).flatMap { $0.isInstalled ? $0 : nil } ?? .apple }

    @ViewBuilder private var navAppPicker: some View {
        let apps = NavApp.allCases.filter(\.isInstalled)
        if apps.count > 1 {
            HStack(spacing: 8) {
                ForEach(apps) { app in
                    Button { navAppRaw = app.rawValue; Haptics.select() } label: {
                        Text(app.name).font(V.label)
                            .foregroundStyle(app == navApp ? V.ground : V.text)
                            .padding(.horizontal, 14).frame(height: 36)
                            .background(Capsule().fill(app == navApp ? V.text : V.raised))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func start(_ item: MKMapItem) {
        Haptics.tap(.medium)
        tracker.start(to: item, route: route, model: model)
        navApp.open(item)
        dismiss()
    }

    // MARK: Under way

    @ViewBuilder private var activeTrip: some View {
        if let estimate = tracker.estimate { liveCard(estimate) }
        if let plan = tracker.plan {
            VButton(title: "Open in \(navApp.name)", icon: "navigation-arrow") {
                navApp.open(MKMapItem(placemark: MKPlacemark(coordinate: plan.coordinate)), name: plan.name)
            }
        }
        if let problem = tracker.activityProblem {
            Text(problem).font(V.label).foregroundStyle(V.danger).fixedSize(horizontal: false, vertical: true)
        }
        VButton(title: "End trip", prominent: false) { tracker.end(); dismiss() }
    }

    private func liveCard(_ estimate: ArrivalEstimate) -> some View {
        let r = estimate.rounded
        let short = estimate.kmShort != nil
        let color = short ? V.danger : V.batteryColor(estimate.percent)
        return VCard(fill: V.raised) {
            VStack(alignment: .leading, spacing: 10) {
                Text(short ? "Not enough charge" : "Arrive with about").eyebrowStyle()
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    Text(short ? "0" : "\(r.arrival)").font(V.sora(64, .ultraLight)).tracking(-2).foregroundStyle(color)
                    Text("%").font(V.sora(20)).foregroundStyle(V.textMuted)
                    Spacer()
                    if let left = tracker.remainingKm {
                        VStack(alignment: .trailing, spacing: 2) {
                            Text(distanceText(left)).font(V.sora(17, .semibold)).foregroundStyle(V.text)
                            Text("to go").font(V.label).foregroundStyle(V.textMuted)
                        }
                    }
                }
                Text(note(estimate, now: tracker.plan?.anchorSoc ?? 0)).font(V.label).foregroundStyle(V.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

/// Now and at arrival, on one bar: the part the trip uses, faded.
private struct ChargeBar: View {
    let now: Double
    let arrival: Double
    let color: Color
    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            ZStack(alignment: .leading) {
                Capsule().fill(V.surface)
                Capsule().fill(color.opacity(0.3)).frame(width: w * min(1, max(0, now / 100)))
                Capsule().fill(color).frame(width: max(arrival > 0 ? 8 : 0, w * min(1, max(0, arrival / 100))))
            }
        }
        .frame(height: 8)
        .accessibilityHidden(true)
    }
}

// MARK: - Search

/// Apple's place search as you type, near the car first.
@MainActor
@Observable
final class PlaceSearch: NSObject, MKLocalSearchCompleterDelegate {
    private(set) var results: [MKLocalSearchCompletion] = []
    private let completer = MKLocalSearchCompleter()

    override init() {
        super.init()
        completer.delegate = self
        completer.resultTypes = [.address, .pointOfInterest]
    }

    var query: String = "" {
        didSet {
            if query.isEmpty { results = [] } else { completer.queryFragment = query }
        }
    }

    func near(_ coordinate: CLLocationCoordinate2D) {
        completer.region = MKCoordinateRegion(center: coordinate, latitudinalMeters: 200_000, longitudinalMeters: 200_000)
    }

    nonisolated func completerDidUpdateResults(_ completer: MKLocalSearchCompleter) {
        let found = completer.results
        Task { @MainActor in self.results = found }
    }

    nonisolated func completer(_ completer: MKLocalSearchCompleter, didFailWithError error: Error) {}
}

/// The last few places a trip went to, so the usual ones are a tap away.
struct RecentPlaces {
    struct Place: Codable, Equatable {
        var name: String
        var subtitle: String
        var latitude: Double
        var longitude: Double
        var mapItem: MKMapItem {
            let item = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(latitude: latitude, longitude: longitude)))
            item.name = name
            return item
        }
    }
    private static let key = "recentPlaces"

    static func load() -> [Place] {
        guard let data = UserDefaults.standard.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([Place].self, from: data)) ?? []
    }

    static func add(_ item: MKMapItem) {
        let c = item.placemark.coordinate
        let place = Place(name: item.name ?? "Destination", subtitle: item.placemark.title ?? "", latitude: c.latitude, longitude: c.longitude)
        var places = load().filter { $0.name != place.name }
        places.insert(place, at: 0)
        UserDefaults.standard.set(try? JSONEncoder().encode(Array(places.prefix(5))), forKey: key)
    }
}

/// The maps apps Klar can hand the route to.
enum NavApp: String, CaseIterable, Identifiable {
    case apple, google, waze
    var id: String { rawValue }

    var name: String {
        switch self {
        case .apple: "Apple Maps"
        case .google: "Google Maps"
        case .waze: "Waze"
        }
    }

    @MainActor var isInstalled: Bool {
        switch self {
        case .apple: true
        case .google: UIApplication.shared.canOpenURL(URL(string: "comgooglemaps://")!)
        case .waze: UIApplication.shared.canOpenURL(URL(string: "waze://")!)
        }
    }

    @MainActor func open(_ item: MKMapItem, name: String? = nil) {
        let c = item.placemark.coordinate
        switch self {
        case .apple:
            if let name { item.name = name }
            item.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeDriving])
        case .google:
            UIApplication.shared.open(URL(string: "comgooglemaps://?daddr=\(c.latitude),\(c.longitude)&directionsmode=driving")!)
        case .waze:
            UIApplication.shared.open(URL(string: "https://waze.com/ul?ll=\(c.latitude),\(c.longitude)&navigate=yes")!)
        }
    }
}
