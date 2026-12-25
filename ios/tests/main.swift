import Foundation

func require(_ value: @autoclosure () -> Bool, _ message: String) {
    if !value() { fatalError(message) }
}
func synthetic(_ x0:Int,_ y0:Int,_ w:Int,_ h:Int) -> ScoreBand? {
    ScoreBandDetector.detect(width:w,height:h) { x,y in
        if y>=y0 && y<y0+14 && x>=x0 && x<x0+220 {
            if x<x0+160 { return (0,162,250) }
            return (244,74,92)
        }
        // Isolated blue toolbar pixel and pale game background must be ignored.
        if x==35 && y>=y0 && y<y0+14 { return (5,160,246) }
        return x<w/2 && y<y0+30 ? (112,173,205) : (211,105,102)
    }
}
for (x,y,w,h) in [(72,71,332,549),(87,93,350,590)] {
    let band = synthetic(x,y,w,h)
    require(band != nil,"missing score strip")
    require(abs(band!.x-Double(x)/Double(w))<0.01,"wrong horizontal position")
    require(abs(band!.y-Double(y+1)/Double(h))<0.01,"wrong vertical position")
    require(band!.left[0]+band!.left[2]<band!.right[0],"overlapping regions")
}
require(ScoreBandDetector.detect(width:332,height:549){_,_ in (20,20,20)} == nil,"blank screen was detected")
var stable = StableReadings()
let read = Reading(left:9274403,right:4008689,confidence:0.98,capturedAt:1,processingMs:1)
require(stable.feed(read, config:.standard) == nil,"sent before confirmation")
require(stable.feed(read, config:.standard) == nil,"sent before confirmation")
require(stable.feed(read, config:.standard) == read,"steady score rejected")
require(stable.feed(nil, config:.standard) == nil,"lost image accepted")
print("iPhone score detector and stable-reading tests passed")
