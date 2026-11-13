import MapKit
import SwiftUI

/// Where to, and what's left when you get there: pick a favourite, a recent place or search, see
/// the charge the car should arrive with over the route on a map, then Start trip opens the route
/// in the owner's maps app while the arrival charge follows along on the Lock Screen and in CarPlay.
struct WhereToSheet: View {
    @Environment(CarModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var search = PlaceSearch()
    @State private var query = ""
    @State private var destination: MKMapItem?
    @State private var route: MKRoute?
    @State private var routing = false
    @State private var routeError: String?
    @State private var favorites = SavedPlaces.favorites.load()
    @State private var recents = SavedPlaces.recents.load()
    /// The favourite being named (new) or renamed, and the name typed so far.
    @State private var naming: SavedPlace?
    @State private var nameDraft = ""
    @State private var activitiesOn = LiveActivities.areOn
    @AppStorage("navApp") private var navAppRaw = NavApp.apple.rawValue
    @FocusState private var searching: Bool
    private var tracker: TripTracker { .shared }

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Trip", title: title, subtitle: subtitle, accessory: favoriteButton) { dismiss() }
            Group {
                if tracker.isActive, destination == nil {
                    ScrollView(showsIndicators: false) {
                        VStack(alignment: .leading, spacing: 12) { activeTrip }.padding(.top, 20).padding(.bottom, 32)
                    }
                } else if let destination {
                    planned(destination).padding(.top, 20).padding(.bottom, 12)
                } else {
                    ScrollView(showsIndicators: false) {
                        VStack(alignment: .leading, spacing: 14) {
                            searchField
                            suggestions
                        }
                        .padding(.top, 20).padding(.bottom, 32)
                    }
                    .scrollDismissesKeyboard(.interactively)
                }
            }
            .padding(.horizontal, V.gutter)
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
        // Back from Settings: Live Activities may have been switched on.
        .onChange(of: phase) { _, phase in if phase == .active { activitiesOn = LiveActivities.areOn } }
        .alert(naming.map { favorites.contains($0) } == true ? "Rename favourite" : "Save as favourite",
               isPresented: Binding(get: { naming != nil }, set: { if !$0 { naming = nil } })) {
            TextField("Name", text: $nameDraft)
            // The default action: iOS shows it as the alert's main button, and Return saves.
            Button("Save") { saveFavorite() }.keyboardShortcut(.defaultAction)
            Button("Cancel", role: .cancel) { naming = nil }
        }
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

    // MARK: Favourites

    /// The star beside Close: saves the destination as a favourite, or takes it off.
    private var favoriteButton: AnyView? {
        guard let destination, !routing else { return nil }
        let place = SavedPlace(destination)
        let saved = favorites.first { $0.isSamePlace(as: place) }
        return AnyView(
            Button {
                Haptics.select()
                if let saved {
                    favorites.removeAll { $0 == saved }
                    SavedPlaces.favorites.save(favorites)
                } else {
                    nameDraft = place.name
                    naming = place
                }
            } label: {
                Image(systemName: saved != nil ? "star.fill" : "star")
                    .font(.system(size: 17, weight: .regular))
                    .foregroundStyle(saved != nil ? V.amber : V.text)
                    .frame(width: 44, height: 44)
                    .glassCircle()
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(saved != nil ? "Remove from favourites" : "Save as favourite")
        )
    }

    private func saveFavorite() {
        guard var place = naming else { return }
        let name = nameDraft.trimmingCharacters(in: .whitespaces)
        if !name.isEmpty { place.name = name }
        if let i = favorites.firstIndex(where: { $0.isSamePlace(as: place) }) {
            favorites[i] = place
        } else {
            favorites.append(place)
        }
        SavedPlaces.favorites.save(favorites)
        // The sheet's title follows a new name.
        if let destination, place.isSamePlace(as: SavedPlace(destination)) { destination.name = place.name; self.destination = destination }
        naming = nil
        Haptics.notify(.success)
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

    @ViewBuilder private var suggestions: some View {
        if query.isEmpty {
            let recentOnly = recents.filter { recent in !favorites.contains { $0.isSamePlace(as: recent) } }
            if !favorites.isEmpty { placesList("Favourites", places: favorites, favorite: true) }
            if !recentOnly.isEmpty { placesList("Recent", places: recentOnly, favorite: false) }
            if favorites.isEmpty, recentOnly.isEmpty {
                Text("See how much charge you'll have when you get there. Klar works it out from your car's own range, and keeps it up to date on the Lock Screen and in CarPlay while you drive.")
                    .font(V.body).foregroundStyle(V.textMuted).padding(.top, 4)
            }
        } else if !search.results.isEmpty {
            section(nil, rows: search.results.prefix(8).enumerated().map { i, result in
                Row(id: i, title: result.title, subtitle: result.subtitle) { pick(result) }
            })
        }
    }

    private func section(_ heading: String?, rows: [Row]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if let heading { Text(heading).eyebrowStyle().padding(.top, 6) }
            VStack(spacing: 0) {
                ForEach(rows) { row in
                    if row.id > 0 { Divider().overlay(V.outline).padding(.leading, 50) }
                    suggestionButton(row)
                }
            }
            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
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

    /// Favourites in the owner's order (hold one and drag it to move it) or the recent places,
    /// newest first. Swipe one left: a favourite to rename or remove it, a recent place to remove
    /// it or make it a favourite. A list for that, sized to its rows so the page scrolls as one.
    private func placesList(_ heading: String, places: [SavedPlace], favorite: Bool) -> some View {
        let rowHeight: CGFloat = 64
        return VStack(alignment: .leading, spacing: 10) {
            Text(heading).eyebrowStyle().padding(.top, 6)
            List {
                ForEach(places, id: \.self) { place in
                    placeRow(place, favorite: favorite)
                        .frame(height: rowHeight)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(V.raised)
                        .listRowSeparatorTint(V.outline)
                        .alignmentGuide(.listRowSeparatorLeading) { _ in 50 }
                        .swipeActions(edge: .trailing, allowsFullSwipe: !favorite) {
                            if favorite {
                                Button(role: .destructive) { removeFavorite(place) } label: { Label("Remove", systemImage: "star.slash") }
                                Button { nameDraft = place.name; naming = place } label: { Label("Rename", systemImage: "pencil") }
                                    .tint(V.outline)
                            } else {
                                Button(role: .destructive) { removeRecent(place) } label: { Label("Remove", systemImage: "trash") }
                                Button { nameDraft = place.name; naming = place } label: { Label("Favourite", systemImage: "star") }
                                    .tint(V.amber)
                            }
                        }
                }
                .onMove(perform: favorite ? { from, to in
                    favorites.move(fromOffsets: from, toOffset: to)
                    SavedPlaces.favorites.save(favorites)
                    Haptics.select()
                } : nil)
            }
            .listStyle(.plain)
            .scrollDisabled(true)
            .scrollContentBackground(.hidden)
            .environment(\.defaultMinListRowHeight, rowHeight)
            .frame(height: rowHeight * CGFloat(places.count))
            .clipShape(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous))
        }
    }

    private func placeRow(_ place: SavedPlace, favorite: Bool) -> some View {
        HStack(spacing: 14) {
            Group {
                if favorite {
                    Image(systemName: "star.fill").font(.system(size: 15)).foregroundStyle(V.amber)
                } else {
                    PhIcon(name: "map-pin", size: 18).foregroundStyle(V.textMuted)
                }
            }
            .frame(width: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(place.name).font(V.body).foregroundStyle(V.text).lineLimit(1)
                if !place.subtitle.isEmpty {
                    Text(place.subtitle).font(V.label).foregroundStyle(V.textMuted).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .onTapGesture { choose(place.mapItem) }
        .accessibilityAddTraits(.isButton)
        .accessibilityAction(named: favorite ? "Rename" : "Save as favourite") { nameDraft = place.name; naming = place }
        .accessibilityAction(named: "Remove") { favorite ? removeFavorite(place) : removeRecent(place) }
    }

    private func removeRecent(_ place: SavedPlace) {
        recents.removeAll { $0.isSamePlace(as: place) }
        SavedPlaces.recents.save(recents)
    }

    private func removeFavorite(_ place: SavedPlace) {
        favorites.removeAll { $0 == place }
        SavedPlaces.favorites.save(favorites)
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
        SavedPlaces.recents.add(SavedPlace(item))
        recents = SavedPlaces.recents.load()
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

    private func changeDestination() {
        destination = nil
        route = nil
        query = ""
        searching = true
    }

    // MARK: The estimate

    private struct Planned {
        let estimate: ArrivalEstimate
        let soc: Double
        let distanceKm: Double
        let time: TimeInterval
        let route: MKRoute
    }

    /// The route Apple found, and what the car should arrive with on it.
    private var currentPlan: Planned? {
        guard let route, let soc = model.status?.stateOfCharge,
              let perPercent = ArrivalEstimate.kmPerPercent(stateOfCharge: soc, rangeKm: model.rangeKm, bestFullRangeKm: model.bestFullRangeKm)
        else { return nil }
        let km = route.distance / 1000
        let average = route.expectedTravelTime > 0 ? route.distance / route.expectedTravelTime * 3.6 : nil
        let estimate = ArrivalEstimate.estimate(stateOfCharge: soc, kmPerPercent: perPercent, distanceKm: km, averageKmh: average)
        return Planned(estimate: estimate, soc: soc, distanceKm: km, time: route.expectedTravelTime, route: route)
    }

    /// The number, the route on a map filling what's left of the screen, then the choices at the
    /// bottom where the thumb is.
    @ViewBuilder private func planned(_ item: MKMapItem) -> some View {
        if routing {
            VStack { Spacer(); ProgressView().tint(V.text); Spacer() }.frame(maxWidth: .infinity)
        } else if let plan = currentPlan {
            VStack(spacing: 12) {
                EstimateCard(estimate: plan.estimate, caption: "\(distanceText(plan.distanceKm)) · \(durationText(plan.time))",
                             note: note(plan.estimate, now: plan.soc))
                RouteMap(route: plan.route)
                    .frame(maxHeight: .infinity)
                    .frame(minHeight: 90)
                if !activitiesOn { activitiesOff }
                navAppPicker
                VButton(title: "Start trip", icon: "navigation-arrow", glass: true) { start(item) }
                VButton(title: "Change destination", prominent: false, height: 52) { changeDestination() }
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                Text(routeError ?? (model.status?.stateOfCharge == nil
                                    ? "Klar needs the car's battery level first. Pull down on the home screen to refresh."
                                    : "Klar needs the car's range to work this out."))
                    .font(V.body).foregroundStyle(V.textMuted)
                Spacer()
                VButton(title: "Change destination", prominent: false, height: 52) { changeDestination() }
            }
        }
    }

    private func note(_ estimate: ArrivalEstimate, now: Double) -> String {
        if let short = estimate.kmShort {
            return "The battery runs out about \(distanceText(short)) before you get there. Charge on the way."
        }
        let base = "From \(Int(now)) % now, using the car's own range. Cold, wind, hills and speed change it."
        return estimate.percent < 10 ? "Tight: under 10 % when you arrive. " + base : base
    }

    private func distanceText(_ km: Double) -> String {
        let value = model.useMiles ? km / 1.609 : km
        let unit = model.useMiles ? "mi" : "km"
        return value < 10 ? String(format: "%.1f \(unit)", value) : "\(Int(value.rounded())) \(unit)"
    }

    private func durationText(_ time: TimeInterval) -> String {
        Duration.seconds(time).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated))
    }

    /// Live Activities off: the arrival charge can't show on the Lock Screen or in CarPlay.
    private var activitiesOff: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Live Activities are off").font(V.body).foregroundStyle(V.text)
                Text("Turn them on to see the arrival charge in CarPlay.").font(V.label).foregroundStyle(V.textMuted)
            }
            Spacer(minLength: 8)
            Button("Turn on") { LiveActivities.openSettings() }
                .font(V.sora(14, .semibold)).foregroundStyle(V.ground)
                .padding(.horizontal, 14).frame(height: 36)
                .background(Capsule().fill(V.amber))
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(V.amber.opacity(0.12)))
        .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(V.amber.opacity(0.35), lineWidth: 1))
    }

    // MARK: Which maps app

    private var navApp: NavApp { NavApp(rawValue: navAppRaw).flatMap { $0.isInstalled ? $0 : nil } ?? .apple }

    /// One button per installed maps app, sharing the width, each with its name set as a wordmark.
    @ViewBuilder private var navAppPicker: some View {
        let apps = NavApp.allCases.filter(\.isInstalled)
        if apps.count > 1 {
            HStack(spacing: 10) {
                ForEach(apps) { app in
                    let selected = app == navApp
                    Button { navAppRaw = app.rawValue; Haptics.select() } label: {
                        app.wordmark
                            .foregroundStyle(selected ? V.ground : V.text)
                            .frame(maxWidth: .infinity).frame(height: 52)
                            .background(Capsule().fill(selected ? V.text : V.raised))
                            .overlay(Capsule().strokeBorder(selected ? .clear : V.outline, lineWidth: 1))
                            .contentShape(Capsule())
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(app.name)
                    .accessibilityAddTraits(selected ? .isSelected : [])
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
        if let estimate = tracker.estimate {
            EstimateCard(estimate: estimate,
                         caption: tracker.remainingKm.map { "\(distanceText($0)) to go" } ?? "Under way",
                         note: note(estimate, now: tracker.plan?.anchorSoc ?? 0))
        }
        if !activitiesOn { activitiesOff }
        if let plan = tracker.plan {
            VButton(title: "Open in \(navApp.name)", icon: "navigation-arrow") {
                navApp.open(MKMapItem(placemark: MKPlacemark(coordinate: plan.coordinate)), name: plan.name)
            }
        }
        if let problem = tracker.activityProblem {
            Text(problem).font(V.label).foregroundStyle(V.danger).fixedSize(horizontal: false, vertical: true)
        }
        VButton(title: "End trip", prominent: false, height: 52) { tracker.end(); dismiss() }
    }
}

// MARK: - Pieces

/// The charge at arrival, as big as the battery on the home screen: the number, the part of the
/// battery the trip uses, distance and time, the band, and what it's worked out from.
private struct EstimateCard: View {
    let estimate: ArrivalEstimate
    let caption: String
    let note: String

    var body: some View {
        let r = estimate.rounded
        let short = estimate.kmShort != nil
        let color = short ? V.danger : V.batteryColor(estimate.percent)
        let start = estimate.percent + estimate.usedPercent
        VStack(alignment: .leading, spacing: 12) {
            Text(short ? "Not enough charge" : "Arrive with about").eyebrowStyle()
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(short ? "0" : "\(r.arrival)")
                    .font(V.sora(116, .ultraLight)).tracking(-5).foregroundStyle(color)
                    .lineLimit(1).minimumScaleFactor(0.5)
                    .contentTransition(.numericText())
                Text("%").font(V.sora(28)).foregroundStyle(V.textMuted)
                Spacer(minLength: 0)
            }
            .padding(.vertical, -10)
            ChargeBar(now: start, arrival: max(0, estimate.percent), color: color)
            HStack(alignment: .firstTextBaseline) {
                Text(caption).font(V.sora(16, .semibold)).foregroundStyle(V.text)
                Spacer(minLength: 8)
                if !short { Text(r.low == r.high ? "\(r.arrival) %" : "\(r.low)–\(r.high) %").font(V.label).foregroundStyle(V.textMuted) }
            }
            Text(note).font(V.label).foregroundStyle(short || estimate.percent < 10 ? color : V.textMuted)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
        .accessibilityElement(children: .combine)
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

/// The route from the car to the destination, framed to fit. For looking, not panning.
private struct RouteMap: View {
    let route: MKRoute

    var body: some View {
        let start = route.polyline.points()[0].coordinate
        let end = route.polyline.points()[route.polyline.pointCount - 1].coordinate
        let rect = route.polyline.boundingMapRect
        let padded = rect.insetBy(dx: -rect.width * 0.25 - 400, dy: -rect.height * 0.25 - 400)
        Map(initialPosition: .rect(padded), interactionModes: []) {
            MapPolyline(route.polyline).stroke(V.cool, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
            Annotation("", coordinate: start) {
                Circle().fill(V.text).frame(width: 30, height: 30)
                    .overlay(PhIcon(name: "car", size: 16).foregroundStyle(V.ground))
            }
            Annotation("", coordinate: end) {
                Circle().fill(V.cool).frame(width: 30, height: 30)
                    .overlay(PhIcon(name: "map-pin", size: 16).foregroundStyle(V.ground))
            }
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
        .colorScheme(.dark)
        .id(ObjectIdentifier(route))
        .clipShape(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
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

// MARK: - Saved places

/// A place a trip went to, or a favourite the owner named.
struct SavedPlace: Codable, Equatable, Hashable {
    var name: String
    var subtitle: String
    var latitude: Double
    var longitude: Double

    init(name: String, subtitle: String, latitude: Double, longitude: Double) {
        self.name = name; self.subtitle = subtitle; self.latitude = latitude; self.longitude = longitude
    }

    init(_ item: MKMapItem) {
        let c = item.placemark.coordinate
        self.init(name: item.name ?? "Destination", subtitle: item.placemark.title ?? "", latitude: c.latitude, longitude: c.longitude)
    }

    /// Within 75 m counts as the same place, whatever it's called.
    func isSamePlace(as other: SavedPlace) -> Bool {
        CLLocation(latitude: latitude, longitude: longitude).distance(from: CLLocation(latitude: other.latitude, longitude: other.longitude)) < 75
    }

    var mapItem: MKMapItem {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(latitude: latitude, longitude: longitude)))
        item.name = name
        return item
    }
}

/// The favourites, in the owner's order, and the last few places a trip went to.
struct SavedPlaces {
    let key: String
    let limit: Int

    static let favorites = SavedPlaces(key: "favoritePlaces", limit: 20)
    static let recents = SavedPlaces(key: "recentPlaces", limit: 5)

    func load() -> [SavedPlace] {
        guard let data = UserDefaults.standard.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([SavedPlace].self, from: data)) ?? []
    }

    func save(_ places: [SavedPlace]) {
        UserDefaults.standard.set(try? JSONEncoder().encode(Array(places.prefix(limit))), forKey: key)
    }

    /// Newest first, once each.
    func add(_ place: SavedPlace) {
        var places = load().filter { !$0.isSamePlace(as: place) }
        places.insert(place, at: 0)
        save(places)
    }
}

// MARK: - Maps apps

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

    /// The app's name set as a wordmark: the way each writes its own name, in type rather than
    /// their logo files (those are their makers' trademarks, with their own rules for use).
    @ViewBuilder var wordmark: some View {
        switch self {
        case .apple:
            HStack(spacing: 2) {
                Image(systemName: "applelogo").font(.system(size: 17, weight: .medium)).offset(y: -1)
                Text("Maps").font(.system(size: 18, weight: .semibold))
            }
        case .google:
            Text("Google Maps").font(.system(size: 17, weight: .medium)).tracking(-0.2)
        case .waze:
            Text("waze").font(.system(size: 19, weight: .heavy, design: .rounded))
        }
    }

    @MainActor var isInstalled: Bool {
        // Screenshots: -demoNavApps YES shows Google Maps beside Apple Maps.
        if Demo.isActive, UserDefaults.standard.bool(forKey: "demoNavApps") { return self != .waze }
        switch self {
        case .apple: return true
        case .google: return UIApplication.shared.canOpenURL(URL(string: "comgooglemaps://")!)
        case .waze: return UIApplication.shared.canOpenURL(URL(string: "waze://")!)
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
