package com.maodou.amll;

/** Closed-form damped spring ported from AMLL utils/spring.ts (MIT github.com/pushkine). */
public class Spring {
    public double mass = 1.0;
    public double damping = 10.0;
    public double stiffness = 100.0;
    public boolean soft = false;

    private double currentPosition = 0;
    private double targetPosition = 0;
    private double currentTime = 0;
    private Solver solver;
    private Solver getV;
    private Solver getV2;

    private boolean queueParamsActive = false;
    private double qMass, qDamping, qStiffness;
    private boolean qSoft;
    private double qTime = 0;

    private boolean queuePositionActive = false;
    private double qPos = 0, qPosTime = 0;

    private interface Solver { double at(double t); }

    public Spring(double initial) {
        targetPosition = initial;
        currentPosition = initial;
        solver = new Solver() { public double at(double t) { return targetPosition; } };
        getV = new Solver() { public double at(double t) { return 0; } };
        getV2 = new Solver() { public double at(double t) { return 0; } };
    }

    private void resetSolver() {
        double curV = getV.at(currentTime);
        currentTime = 0;
        solver = solveSpring(currentPosition, curV, targetPosition, 0);
        getV = derivative(solver);
        getV2 = derivative(getV);
    }

    public boolean arrived() {
        return Math.abs(targetPosition - currentPosition) < 0.01
                && Math.abs(getV.at(currentTime)) < 0.01
                && Math.abs(getV2.at(currentTime)) < 0.01
                && !queueParamsActive && !queuePositionActive;
    }

    public void setPosition(double target) {
        targetPosition = target;
        currentPosition = target;
        queueParamsActive = false;
        queuePositionActive = false;
        solver = new Solver() { public double at(double t) { return targetPosition; } };
        getV = new Solver() { public double at(double t) { return 0; } };
        getV2 = new Solver() { public double at(double t) { return 0; } };
    }

    public void update(double deltaMs) {
        double dt = deltaMs / 1000.0;
        currentTime += dt;
        currentPosition = solver.at(currentTime);
        if (queueParamsActive) {
            qTime -= dt;
            if (qTime <= 0) {
                queueParamsActive = false;
                mass = qMass; damping = qDamping; stiffness = qStiffness; soft = qSoft;
                resetSolver();
            }
        }
        if (queuePositionActive) {
            qPosTime -= dt;
            if (qPosTime <= 0) {
                queuePositionActive = false;
                double p = qPos;
                setTargetPosition(p, 0);
            }
        }
        if (arrived()) setPosition(targetPosition);
    }

    public void updateParams(double mass, double damping, double stiffness, boolean soft, double delayMs) {
        double delaySecs = delayMs / 1000.0;
        if (delaySecs > 0) {
            this.qMass = mass; this.qDamping = damping; this.qStiffness = stiffness; this.qSoft = soft;
            this.qTime = delaySecs;
            this.queueParamsActive = true;
        } else {
            this.queueParamsActive = false;
            this.mass = mass; this.damping = damping; this.stiffness = stiffness; this.soft = soft;
            resetSolver();
        }
    }

    public void setTargetPosition(double target, double delayMs) {
        double delaySecs = delayMs / 1000.0;
        if (delaySecs <= 0 && Math.abs(targetPosition - target) < 0.001) {
            queuePositionActive = false;
            return;
        }
        if (delaySecs > 0) {
            qPos = target; qPosTime = delaySecs; queuePositionActive = true;
        } else {
            queuePositionActive = false;
            targetPosition = target;
            resetSolver();
        }
    }

    public void setTargetPosition(double target) { setTargetPosition(target, 0); }

    public double getCurrentPosition() { return currentPosition; }
    public double getTargetPosition() { return targetPosition; }

    private Solver solveSpring(double from, double velocity, double to, double delay) {
        double delta = to - from;
        double k = stiffness, d = damping, m = mass;
        if (soft || 1.0 <= d / (2.0 * Math.sqrt(k * m))) {
            double af = -Math.sqrt(k / m);
            double leftover = -af * delta - velocity;
            final double fFrom = from, fTo = to, fDelta = delta, fLeft = leftover, fAf = af;
            return new Solver() {
                public double at(double t) {
                    t -= delay;
                    if (t < 0) return fFrom;
                    return fTo - (fDelta + t * fLeft) * Math.exp(t * fAf);
                }
            };
        }
        double dampingFrequency = Math.sqrt(4.0 * m * k - d * d);
        double leftover = (d * delta - 2.0 * m * velocity) / dampingFrequency;
        final double dfm = (0.5 * dampingFrequency) / m;
        final double dm = -(0.5 * d) / m;
        final double fFrom = from, fTo = to, fDelta = delta, fLeft = leftover;
        return new Solver() {
            public double at(double t) {
                t -= delay;
                if (t < 0) return fFrom;
                return fTo - (Math.cos(t * dfm) * fDelta + Math.sin(t * dfm) * fLeft) * Math.exp(t * dm);
            }
        };
    }

    private static Solver derivative(final Solver f) {
        final double h = 0.001;
        return new Solver() {
            public double at(double x) { return (f.at(x + h) - f.at(x - h)) / (2 * h); }
        };
    }
}
