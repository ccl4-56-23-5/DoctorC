using System;
namespace LiteLaunchPrivacyCurtain {
    internal sealed class IdleFade {
        internal const long DurationMs = 60000;
        private long last;
        private readonly bool[] waking = new bool[256];
        internal int Shade(long now) {
            double t = Math.Min(1.0, Math.Max(0, now - last) / (double)DurationMs);
            return (int)Math.Round(255 * t * t);
        }
        internal void Touch(long now) { last = now; }
        internal bool Consume(uint key, bool up, long now, int visibleShade) {
            if (key >= waking.Length) return true;
            if (up) {
                bool consumed = waking[key];
                waking[key] = false;
                return consumed;
            }
            if (Math.Max(visibleShade, Shade(now)) > 204) waking[key] = true;
            Touch(now);
            return waking[key];
        }
    }
}
