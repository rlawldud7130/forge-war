import SwiftUI
import Charts

private let allyBlue = Color(red: 0.055, green: 0.32, blue: 0.83)
private let enemyRed = Color(red: 0.78, green: 0.12, blue: 0.20)
private let muted = Color(red: 0.31, green: 0.35, blue: 0.40)
private let surface = Color(red: 0.96, green: 0.97, blue: 0.98)

@main
struct ForgeWarApp: App {
    @StateObject private var model = ForgeModel()
    var body: some Scene {
        WindowGroup {
            ContentView(model: model)
                .preferredColorScheme(.light)
                .task { await model.connect() }
        }
    }
}

struct ContentView: View {
    @ObservedObject var model: ForgeModel
    @State private var selected = 0
    @State private var consent = false
    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("FORGE WAR").font(.system(size: 17, weight: .black)).tracking(0.9)
                Spacer()
                HStack(spacing: 5) {
                    Circle().fill(model.connected ? Color.green : Color.orange).frame(width: 8, height: 8)
                    Text(model.connected ? "연결됨" : "연결 안 됨").font(.caption.weight(.semibold))
                }
                .foregroundStyle(model.connected ? Color(red:0.08,green:0.42,blue:0.23) : muted)
                .accessibilityElement(children: .combine)
            }
            .padding(.horizontal, 20).padding(.vertical, 15)
            Divider()
            TabView(selection: $selected) {
                dashboard
                    .tabItem { Label("점수판", systemImage: "chart.xyaxis.line") }
                    .tag(0)
                sender
                    .tabItem { Label("송신", systemImage: "antenna.radiowaves.left.and.right") }
                    .tag(1)
            }
            .tint(allyBlue)
        }
        .background(Color.white)
    }

    private var dashboard: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    Text("클랜전 점수판").font(.title2.bold())
                    Spacer()
                    Text(model.connected && model.state?.live == true ? "실시간" : "마지막 기록")
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .foregroundStyle(model.connected && model.state?.live == true ? allyBlue : muted)
                        .background(surface, in: Capsule())
                }
                if let command = model.state?.command {
                    let fire = command.action == "fire"
                    Label(fire ? "발사" : "발사 대기", systemImage: "exclamationmark.triangle.fill")
                        .font(.headline).foregroundStyle(fire ? enemyRed : Color(red:0.48,green:0.31,blue:0.01))
                        .frame(maxWidth:.infinity, alignment:.leading)
                        .padding(14).background(fire ? enemyRed.opacity(0.10) : Color.orange.opacity(0.14), in: RoundedRectangle(cornerRadius:12))
                }
                HStack(spacing: 10) {
                    scoreCard("아군", model.state?.score?.left, allyBlue)
                    scoreCard("적군", model.state?.score?.right, enemyRed)
                }
                if let score = model.state?.score {
                    let diff = score.left - score.right
                    HStack {
                        Text(diff > 0 ? "아군 우세" : diff < 0 ? "적군 우세" : "동점")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(diff > 0 ? allyBlue : diff < 0 ? enemyRed : muted)
                        Spacer()
                        Text(abs(diff).formatted()).font(.title3.weight(.bold).monospacedDigit())
                    }
                    .padding(14).background(surface, in: RoundedRectangle(cornerRadius:12))
                }
                HStack(spacing: 10) {
                    metric("아군 온라인", model.state.map { String($0.teamOnline) } ?? "—", allyBlue)
                    metric("적 온라인", model.state.flatMap { $0.online }.map { "\($0.online)/\($0.total)" } ?? "—", enemyRed)
                }
                VStack(alignment:.leading,spacing:12) {
                    HStack { Text("점수 흐름").font(.headline); Spacer(); Text("\(model.history.count)개").font(.caption).foregroundStyle(muted) }
                    HStack(spacing: 16) {
                        legend("아군", allyBlue); legend("적군", enemyRed)
                    }
                    if model.history.isEmpty {
                        Text("점수 기록이 없습니다.").foregroundStyle(muted).frame(maxWidth:.infinity,minHeight:140)
                    } else {
                        Chart {
                            ForEach(model.history) { point in
                                let date = Date(timeIntervalSince1970: Double(point.at)/1000)
                                LineMark(x:.value("시간",date),y:.value("점수",point.left))
                                    .foregroundStyle(by:.value("구분","아군"))
                                    .lineStyle(StrokeStyle(lineWidth:3))
                                LineMark(x:.value("시간",date),y:.value("점수",point.right))
                                    .foregroundStyle(by:.value("구분","적군"))
                                    .lineStyle(StrokeStyle(lineWidth:3))
                            }
                        }
                        .chartForegroundStyleScale(["아군":allyBlue,"적군":enemyRed])
                        .chartLegend(.hidden)
                        .chartYAxis {
                            AxisMarks(position:.leading) { value in
                                AxisGridLine(stroke: StrokeStyle(lineWidth:1)).foregroundStyle(Color.gray.opacity(0.25))
                                AxisValueLabel {
                                    if let number = value.as(Double.self) {
                                        Text(number.formatted(.number.notation(.compactName))).font(.caption.weight(.medium)).foregroundStyle(muted)
                                    }
                                }
                            }
                        }
                        .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
                        .frame(height:190)
                        .accessibilityLabel("아군과 적군 점수 흐름")
                    }
                }.panel()
                HStack {
                    Text("송신자 \(model.state?.active ?? 0)명")
                    Spacer()
                    Text(model.rtt.map { "지연 \($0)ms" } ?? "연결 대기")
                }.font(.caption.weight(.medium)).foregroundStyle(muted)
                if !model.connected {
                    Button("서버 다시 연결") { Task { await model.connect() } }
                        .buttonStyle(PrimaryButton()).disabled(model.connecting)
                    Text(model.status).font(.footnote).foregroundStyle(muted)
                }
            }.padding(20)
        }
        .background(Color.white)
    }

    private var sender: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                Text("점수 송신").font(.title2.bold())
                if !model.senderSupported {
                    Label("수신 전용 검사 버전 · 송신에는 iOS 27 SDK가 필요합니다.", systemImage:"info.circle")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(muted).panel()
                }
                Text("화면 공유를 시작한 뒤 게임의 전쟁 점수 화면으로 이동하세요. 화면은 기기에서만 처리합니다.")
                    .font(.subheadline).foregroundStyle(muted)
                HStack {
                    Image(systemName:model.acknowledged ? "checkmark.circle.fill" : model.capturing ? "hourglass" : "circle.dashed")
                        .foregroundStyle(model.acknowledged ? Color.green : allyBlue)
                    Text(model.senderStatus).font(.subheadline.weight(.semibold))
                    Spacer()
                }.panel()
                HStack(spacing:10) {
                    scoreCard("인식 아군",model.captured?.left,allyBlue)
                    scoreCard("인식 적군",model.captured?.right,enemyRed)
                }
                HStack(spacing:10) {
                    metric("인식 신뢰도",model.captured.map { "\(Int($0.confidence*100))%" } ?? "—",allyBlue)
                    metric("서버 응답",model.rtt.map { "\($0)ms" } ?? "—",muted)
                }
                Toggle(isOn:$consent) {
                    Text("게임 화면 캡처 및 숫자 송신에 동의합니다.").font(.subheadline.weight(.medium))
                }.tint(allyBlue).disabled(!model.senderSupported || model.capturing).panel()
                Button {
                    model.prepareSender()
                } label: {
                    Label("화면 공유 · 송신 시작", systemImage:"record.circle")
                }
                .buttonStyle(PrimaryButton())
                .disabled(!model.senderSupported || !consent || !model.connected || !model.clockReady || model.capturing || model.stopping)
                Button {
                    Task { await model.stopSender(); consent = false }
                } label: {
                    Label("송신 중지",systemImage:"stop.circle")
                        .frame(maxWidth:.infinity).padding(14)
                }.font(.headline).foregroundStyle(enemyRed)
                    .background(enemyRed.opacity(0.08),in:RoundedRectangle(cornerRadius:12))
                    .disabled(!model.capturing)
                if !model.connected {
                    Button("서버 다시 연결") { Task { await model.connect() } }
                        .buttonStyle(PrimaryButton()).disabled(model.connecting)
                }
                VStack(alignment:.leading,spacing:8) {
                    Text("사용 방법").font(.headline)
                    Text("1. 화면 공유를 허용하세요.")
                    Text("2. 포지마스터 전쟁 화면으로 이동하세요.")
                    Text("3. 숫자가 확인되면 송신을 시작합니다.")
                    Text("4. 게임 화면을 벗어나면 송신이 중지됩니다.")
                }.font(.subheadline).foregroundStyle(muted).panel()
                Text(model.senderSupported ? "iOS 27 이상 · 시험 버전. 실제 게임 점수 인식 검증 후 사용하세요." : "수신 전용 · 실기기 테스트 전 검사 버전")
                    .font(.caption).foregroundStyle(muted)
            }.padding(20)
        }
        .background(Color.white)
    }

    private func scoreCard(_ title: String, _ score: Int64?, _ color: Color) -> some View {
        VStack(alignment:.leading,spacing:8) {
            Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(color)
            Text(score?.formatted() ?? "—")
                .font(.system(size:25,weight:.bold,design:.rounded).monospacedDigit())
                .lineLimit(1).minimumScaleFactor(0.45).foregroundStyle(color)
        }.frame(maxWidth:.infinity,alignment:.leading).padding(14)
            .background(color.opacity(0.08),in:RoundedRectangle(cornerRadius:12))
            .accessibilityElement(children:.combine)
    }
    private func metric(_ label: String, _ value: String, _ color: Color) -> some View {
        VStack(alignment:.leading,spacing:6) {
            Text(label).font(.caption.weight(.medium)).foregroundStyle(muted)
            Text(value).font(.title3.weight(.bold).monospacedDigit()).foregroundStyle(color).lineLimit(1)
        }.frame(maxWidth:.infinity,alignment:.leading).panel()
    }
    private func legend(_ label: String, _ color: Color) -> some View {
        HStack(spacing:5) {
            Capsule().fill(color).frame(width:18,height:4)
            Text(label).font(.caption.weight(.semibold)).foregroundStyle(muted)
        }
    }
}

private extension View {
    func panel() -> some View {
        self.padding(14)
            .background(Color.white,in:RoundedRectangle(cornerRadius:12))
            .overlay { RoundedRectangle(cornerRadius:12).strokeBorder(Color.gray.opacity(0.23),lineWidth:1) }
    }
}

private struct PrimaryButton: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.headline)
            .frame(maxWidth:.infinity).padding(.vertical,15)
            .foregroundStyle(Color.white)
            .background(enabled ? allyBlue : Color.gray,in:RoundedRectangle(cornerRadius:12))
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}
