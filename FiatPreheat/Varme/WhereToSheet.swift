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
    @State private var showUnlock = false
    @AppStorage("navApp") private var navAppRaw = NavApp.apple.rawValue
    @Namespace private var navThumb
    @FocusState private var searching: Bool
    private var tracker: TripTracker { .shared }

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Trip", title: title, subtitle: subtitle, accessory: favoriteButton) { dismiss() }
            if tracker.isActive, destination == nil {
                GeometryReader { geo in
                    // Wide (an iPhone Duo opened up): the trip beside a map of where it goes, as when planning.
                    if geo.size.width > 560, let plan = tracker.plan {
                        HStack(alignment: .top, spacing: 16) {
                            VStack(spacing: 12) { activeTrip(fills: true) }
                                .frame(width: min(360, geo.size.width * 0.45))
                            TripMap(car: model.location?.coordinate, destination: plan.coordinate)
                                .frame(maxHeight: .infinity)
                        }
                        .padding(.top, 20).padding(.bottom, 12)
                    } else {
                        ScrollView(showsIndicators: false) {
                            VStack(alignment: .leading, spacing: 12) { activeTrip(fills: false) }.padding(.top, 20).padding(.bottom, 32)
                        }
                    }
                }
                .padding(.horizontal, V.gutter)
            } else if let destination {
                planned(destination).padding(.top, 20).padding(.bottom, 12).padding(.horizontal, V.gutter)
            } else {
                searchList
            }
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet()
        .sheet(isPresented: $showUnlock) { UnlockSheet() }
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
        .alert(naming.map { favorites.contains($0) } == true ? LocalizedStringKey("Rename favourite") : LocalizedStringKey("Save as favourite"),
               isPresented: Binding(get: { naming != nil }, set: { if !$0 { naming = nil } })) {
            TextField("Name", text: $nameDraft)
            // The default action: iOS shows it as the alert's main button, and Return saves.
            Button("Save") { saveFavorite() }.keyboardShortcut(.defaultAction)
            Button("Cancel", role: .cancel) { naming = nil }
        }
    }

    private var title: String {
        if let destination { return destination.name ?? String(localized: "Destination") }
        if tracker.isActive, let plan = tracker.plan { return plan.name }
        return String(localized: "Where to?")
    }

    private var subtitle: String? {
        if destination == nil, tracker.isActive { return String(localized: "Under way · \(model.carName)") }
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
            .accessibilityLabel(saved != nil ? LocalizedStringKey("Remove from favourites") : LocalizedStringKey("Save as favourite"))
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

    /// Search, favourites and recent places as iOS's own grouped list, in Klar's colours: the
    /// system draws the rounded cards, the swipe actions and the drag to reorder.
    private var searchList: some View {
        let recentOnly = recents.filter { recent in !favorites.contains { $0.isSamePlace(as: recent) } }
        return List {
            Section {
                searchField
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
            }
            if query.isEmpty {
                if !favorites.isEmpty {
                    Section {
                        ForEach(favorites, id: \.self) { place in
                            placeRow(place, favorite: true)
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    Button { removeFavorite(place) } label: { Label("Remove", systemImage: "star.slash") }
                                        .tint(V.danger)
                                    Button { nameDraft = place.name; naming = place } label: { Label("Rename", systemImage: "pencil") }
                                        .tint(V.outline)
                                }
                        }
                        .onMove { from, to in
                            favorites.move(fromOffsets: from, toOffset: to)
                            SavedPlaces.favorites.save(favorites)
                        }
                    } header: { listHeader("Favourites") }
                }
                if !recentOnly.isEmpty {
                    Section {
                        ForEach(recentOnly, id: \.self) { place in
                            placeRow(place, favorite: false)
                                .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                                    Button { removeRecent(place) } label: { Label("Remove", systemImage: "trash") }
                                        .tint(V.danger)
                                    Button { nameDraft = place.name; naming = place } label: { Label("Favourite", systemImage: "star") }
                                        .tint(V.amber)
                                }
                        }
                    } header: { listHeader("Recent") }
                }
                if favorites.isEmpty, recentOnly.isEmpty {
                    Section {
                        Text("See how much charge you'll have when you get there. Klar works it out from your car's own range, and keeps it up to date on the Lock Screen and in CarPlay while you drive.")
                            .font(V.body).foregroundStyle(V.textMuted)
                            .listRowInsets(EdgeInsets(top: 4, leading: 4, bottom: 4, trailing: 4))
                            .listRowBackground(Color.clear)
                    }
                }
            } else if !search.results.isEmpty {
                Section {
                    ForEach(Array(search.results.prefix(8).enumerated()), id: \.offset) { _, result in
                        placeButton(title: result.title, subtitle: result.subtitle, icon: AnyView(pinIcon)) { pick(result) }
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .contentMargins(.horizontal, V.gutter, for: .scrollContent)
        .contentMargins(.top, 12, for: .scrollContent)
        .listSectionSpacing(18)
        .environment(\.defaultMinListRowHeight, 60)
    }

    private func listHeader(_ text: LocalizedStringKey) -> some View {
        Text(text).eyebrowStyle().textCase(nil)
            .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 8, trailing: 0))
    }

    private var pinIcon: some View { PhIcon(name: "map-pin", size: 18).foregroundStyle(V.textMuted) }

    private func placeRow(_ place: SavedPlace, favorite: Bool) -> some View {
        placeButton(title: place.name, subtitle: place.subtitle,
                    icon: favorite ? AnyView(Image(systemName: "star.fill").font(.system(size: 15)).foregroundStyle(V.amber)) : AnyView(pinIcon)) {
            choose(place.mapItem)
        }
        .accessibilityAction(named: favorite ? LocalizedStringKey("Rename") : LocalizedStringKey("Save as favourite")) { nameDraft = place.name; naming = place }
        .accessibilityAction(named: "Remove") { favorite ? removeFavorite(place) : removeRecent(place) }
    }

    /// One row: icon, name, the address under it. Tap to go there.
    private func placeButton(title: String, subtitle: String, icon: AnyView, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                icon.frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(V.body).foregroundStyle(V.text).lineLimit(1)
                    if !subtitle.isEmpty {
                        Text(subtitle).font(V.label).foregroundStyle(V.textMuted).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(V.raised)
        .listRowSeparatorTint(V.outline)
        .listRowInsets(EdgeInsets(top: 10, leading: 14, bottom: 10, trailing: 14))
        .alignmentGuide(.listRowSeparatorLeading) { d in d[.leading] + 36 }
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
            if let item { choose(item) } else { routing = false; routeError = String(localized: "Couldn't find that place.") }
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
                if route == nil { routeError = String(localized: "Apple Maps has no driving route there.") }
                // Screenshots and checks: -demoStartTrip YES starts it as if tapped (no maps app opens).
                if route != nil, Demo.isActive, UserDefaults.standard.bool(forKey: "demoStartTrip") {
                    tracker.start(to: item, route: route, model: model)
                }
            } catch {
                routeError = String(localized: "Apple Maps has no driving route there.")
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
        let estimate = ArrivalEstimate.estimate(stateOfCharge: soc, kmPerPercent: perPercent, distanceKm: km,
                                                factor: ArrivalEstimate.routeFactor(route),
                                                correction: TripLearning.correction * ArrivalEstimate.temperatureFactor(celsius: model.outsideTemperature),
                                                startCost: ArrivalEstimate.startCost(celsius: model.outsideTemperature))
        return Planned(estimate: estimate, soc: soc, distanceKm: km, time: route.expectedTravelTime, route: route)
    }

    /// The number, the route on a map filling what's left of the screen, then the choices at the
    /// bottom where the thumb is.
    @ViewBuilder private func planned(_ item: MKMapItem) -> some View {
        if routing {
            VStack { Spacer(); ProgressView().tint(V.text); Spacer() }.frame(maxWidth: .infinity)
        } else if let plan = currentPlan {
            let estimate = EstimateCard(estimate: plan.estimate, caption: "\(distanceText(plan.distanceKm)) · \(durationText(plan.time))",
                                        note: note(plan.estimate, now: plan.soc))
            GeometryReader { geo in
                // A wide sheet (an iPhone Duo opened up): the numbers and buttons beside a tall map,
                // rather than one card stretched across the whole width.
                if geo.size.width > 560 {
                    HStack(alignment: .top, spacing: 16) {
                        VStack(spacing: 12) {
                            estimate.fills(true)
                            planActions(item)
                        }
                        .frame(width: min(360, geo.size.width * 0.45))
                        RouteMap(route: plan.route).frame(maxHeight: .infinity)
                    }
                } else {
                    VStack(spacing: 12) {
                        estimate
                        RouteMap(route: plan.route)
                            .frame(maxHeight: .infinity)
                            .frame(minHeight: 90)
                        planActions(item)
                    }
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                Text(routeError ?? (model.status?.stateOfCharge == nil
                                    ? String(localized: "Klar needs the car's battery level first. Pull down on the home screen to refresh.")
                                    : String(localized: "Klar needs the car's range to work this out.")))
                    .font(V.body).foregroundStyle(V.textMuted)
                Spacer()
                VButton(title: "Change destination", prominent: false, height: 52) { changeDestination() }
            }
        }
    }

    @ViewBuilder private func planActions(_ item: MKMapItem) -> some View {
        if !activitiesOn { activitiesOff }
        navAppPicker
        if !Unlock.shared.isUnlocked {
            Text("Following trips live is part of Klar's subscription.")
                .font(V.label).foregroundStyle(V.textMuted)
        }
        VButton(title: "Start trip", icon: "navigation-arrow", glass: true) { start(item) }
        VButton(title: "Change destination", prominent: false, height: 52) { changeDestination() }
    }

    private func note(_ estimate: ArrivalEstimate, now: Double) -> String {
        if let short = estimate.kmShort {
            return String(localized: "The battery runs out about \(distanceText(short)) before you get there. Charge on the way.")
        }
        return estimate.percent < 10
            ? String(localized: "Tight: under 10 % when you arrive. From \(Int(now)) % now, using the car's own range. Cold, wind, hills and speed change it.")
            : String(localized: "From \(Int(now)) % now, using the car's own range. Cold, wind, hills and speed change it.")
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

    /// The installed maps apps as one segmented control: a single track, the chosen app on a
    /// white thumb that slides across, each name set as a wordmark.
    @ViewBuilder private var navAppPicker: some View {
        let apps = NavApp.allCases.filter(\.isInstalled)
        if apps.count > 1 {
            HStack(spacing: 0) {
                ForEach(apps) { app in
                    let selected = app == navApp
                    Button {
                        guard !selected else { return }
                        Haptics.select()
                        withAnimation(.spring(response: 0.35, dampingFraction: 0.82)) { navAppRaw = app.rawValue }
                    } label: {
                        app.wordmark
                            .foregroundStyle(selected ? V.ground : V.textMuted)
                            .frame(maxWidth: .infinity).frame(height: 44)
                            .background {
                                if selected {
                                    Capsule().fill(V.text)
                                        .shadow(color: .black.opacity(0.35), radius: 6, y: 2)
                                        .matchedGeometryEffect(id: "navThumb", in: navThumb)
                                }
                            }
                            .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(app.name)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .padding(4)
            .background(Capsule().fill(V.raised))
            .overlay(Capsule().strokeBorder(V.outline.opacity(0.6), lineWidth: 1))
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Navigate with")
        }
    }

    private func start(_ item: MKMapItem) {
        guard Unlock.shared.isUnlocked else { showUnlock = true; return }
        Haptics.tap(.medium)
        tracker.start(to: item, route: route, model: model)
        navApp.open(item)
        dismiss()
    }

    // MARK: Under way

    @ViewBuilder private func activeTrip(fills: Bool) -> some View {
        if let estimate = tracker.estimate {
            EstimateCard(estimate: estimate,
                         caption: tracker.remainingKm.map { String(localized: "\(distanceText($0)) to go") } ?? String(localized: "Under way"),
                         note: note(estimate, now: tracker.plan?.anchorSoc ?? 0))
                .fills(fills)
        } else if fills {
            Spacer(minLength: 0)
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
    var fills = false

    func fills(_ on: Bool) -> Self { var c = self; c.fills = on; return c }

    var body: some View {
        let r = estimate.rounded
        let short = estimate.kmShort != nil
        let color = short ? V.danger : V.batteryColor(estimate.percent)
        let start = estimate.percent + estimate.usedPercent
        VStack(alignment: .leading, spacing: 12) {
            Text(short ? LocalizedStringKey("Not enough charge") : LocalizedStringKey("Arrive with about")).eyebrowStyle()
            // Stretched: the number sits in the middle of the room, between the label and the details.
            if fills { Spacer(minLength: 0) }
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(short ? "0" : "\(r.arrival)")
                    .font(V.sora(116, .ultraLight)).tracking(-5).foregroundStyle(color)
                    .lineLimit(1).minimumScaleFactor(0.5)
                    .contentTransition(.numericText())
                Text("%").font(V.sora(28)).foregroundStyle(V.textMuted)
                Spacer(minLength: 0)
            }
            .padding(.vertical, -10)
            if fills { Spacer(minLength: 0) }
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
        .frame(maxWidth: .infinity, maxHeight: fills ? .infinity : nil, alignment: .topLeading)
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

/// Where the car is and where the trip goes, for a trip under way (no route is kept once it starts).
private struct TripMap: View {
    let car: CLLocationCoordinate2D?
    let destination: CLLocationCoordinate2D

    var body: some View {
        let points = [car, destination].compactMap { $0 }.map(MKMapPoint.init)
        let rect = points.dropFirst().reduce(MKMapRect(origin: points[0], size: MKMapSize(width: 0, height: 0))) {
            $0.union(MKMapRect(origin: $1, size: MKMapSize(width: 0, height: 0)))
        }
        let padded = rect.insetBy(dx: -rect.width * 0.3 - 4000, dy: -rect.height * 0.3 - 4000)
        Map(initialPosition: .rect(padded), interactionModes: []) {
            if let car {
                Annotation("", coordinate: car) {
                    Circle().fill(V.text).frame(width: 30, height: 30)
                        .overlay(PhIcon(name: "car", size: 16).foregroundStyle(V.ground))
                }
            }
            Annotation("", coordinate: destination) {
                Circle().fill(V.cool).frame(width: 30, height: 30)
                    .overlay(PhIcon(name: "map-pin", size: 16).foregroundStyle(V.ground))
            }
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
        .colorScheme(.dark)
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
        self.init(name: item.name ?? String(localized: "Destination"), subtitle: item.placemark.title ?? "", latitude: c.latitude, longitude: c.longitude)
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
