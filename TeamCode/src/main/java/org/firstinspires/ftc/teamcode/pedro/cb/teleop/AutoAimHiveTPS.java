package org.firstinspires.ftc.teamcode.pedro.cb.teleop;

import com.pedropathing.api.PoseFactory;
import com.pedropathing.follower.Follower;
import com.pedropathing.math.Pose;
import com.qualcomm.ftccommon.SoundPlayer;
import com.qualcomm.robotcore.eventloop.opmode.OpMode;
import com.qualcomm.robotcore.eventloop.opmode.TeleOp;
import com.qualcomm.robotcore.hardware.CRServo;
import com.qualcomm.robotcore.hardware.DcMotor;
import com.qualcomm.robotcore.hardware.DcMotorEx;
import com.qualcomm.robotcore.hardware.Servo;
import com.qualcomm.robotcore.hardware.VoltageSensor;
import com.qualcomm.robotcore.util.ElapsedTime;

import org.firstinspires.ftc.robotcore.external.android.AndroidSoundPool;
import org.firstinspires.ftc.robotcore.external.navigation.CurrentUnit;
import org.firstinspires.ftc.teamcode.pedro.Constants;
import org.firstinspires.ftc.teamcode.pedro.cb.utility.LimelightClusterTracker;
import org.firstinspires.ftc.teamcode.pedro.cb.utility.OpModeStorage;
import org.firstinspires.ftc.teamcode.pedro.cb.utility.ShooterPIDF;

@TeleOp(name = "TELEOP: Auto Hive TPS", group = "Competition")
public class AutoAimHiveTPS extends OpMode {

    private enum ShotPreset {
        NONE,
        CORNER,
        FLOWER,
        WALL
    }

    private static final int PIPELINE_RED_CONSOLIDATED = 4;
    private static final int PIPELINE_BLUE_CONSOLIDATED = 5;

    private static final double MAX_SHOOTER_TPS = 2800.0;
    private static final double TPS_TRIM_STEP = 25.0;
    private static final double VELOCITY_TOLERANCE_TPS = 40.0;

    private static final double TPS_Poll_Wall = 1590.0;
    private static final double TPS_Nect_Wall = 1750.0;

    private static final double TPS_Poll_Corner = 1690.0;
    private static final double TPS_Nect_Corner = 1825.0;

    private static final double TPS_Poll_Flower = 1615.0;
    private static final double TPS_Nect_Flower = 1760.0;

    // Calibrated points from DistanceTPSCalibration_bioBuzz.csv (sorted by Dist, duplicates averaged)
    private static final double[] POLLEN_DIST_IN = {56.0, 61.4, 62.6, 63.1, 63.5, 70.5, 71.9};
    private static final double[] POLLEN_TPS_VAL = {1615.0, 1590.0, 1602.5, 1615.0, 1615.0, 1690.0, 1690.0};

    private static final double[] NECTAR_DIST_IN = {56.0, 61.0, 63.1, 63.5, 63.9, 71.9};
    private static final double[] NECTAR_TPS_VAL = {1740.0, 1750.0, 1760.0, 1750.0, 1780.0, 1825.0};

    private final ElapsedTime tagRumbleTimer = new ElapsedTime();
    private boolean wasTagVisible = false;

    private final PoseFactory poseFactory = PoseFactory.degrees();
    private final LimelightClusterTracker clusterTracker = new LimelightClusterTracker();
    private Follower follower;

    private AndroidSoundPool androidSoundPool;
    private Servo Plow;
    private Servo PlowL;
    private CRServo PllnKick;
    private CRServo PllnKick2;
    private CRServo NectKick;
    private DcMotor Intake;
    private VoltageSensor ControlHub_VoltageSensor;
    private VoltageSensor ExpansionHub2_VoltageSensor;

    private boolean leftstickStrafe = false;
    private boolean prevStickTogglePressed = false;

    private boolean prevDpadUp = false;
    private boolean prevDpadDown = false;
    private boolean prevDpadLeft = false;
    private boolean prevDpadRight = false;
    private boolean controllerCheckDone = false;

    // 0 = Red (Pipeline 4, tags 30-37), 1 = Blue (Pipeline 5, tags 38-45)
    private int allianceIndex = 0;

    private ShotPreset activePreset = ShotPreset.NONE;
    private String activeTpsSource = "Idle";

    private double lastValidDistInches = -1.0;
    private double pollOffsetTps = 0.0;
    private double nectOffsetTps = 0.0;
    private double pollTargetTps = 0.0;
    private double nectTargetTps = 0.0;

    private final ElapsedTime loopTimer = new ElapsedTime();
    private double lastLoopMs = 0.0;

    @Override
    public void init() {
        follower = Constants.create(hardwareMap);

        Pose initialPose = poseFactory.of(0, 0, 0);
        follower.setPose(initialPose);
        follower.update();

        ShooterPIDF.init(hardwareMap);

        Plow = hardwareMap.get(Servo.class, "Plow");
        PlowL = hardwareMap.get(Servo.class, "PlowL");
        PllnKick = hardwareMap.get(CRServo.class, "PllnKick");
        PllnKick2 = hardwareMap.get(CRServo.class, "PllnKick2");
        NectKick = hardwareMap.get(CRServo.class, "NectKick");
        Intake = hardwareMap.get(DcMotor.class, "Intake");

        ControlHub_VoltageSensor = hardwareMap.get(VoltageSensor.class, "Control Hub");
        ExpansionHub2_VoltageSensor = hardwareMap.get(VoltageSensor.class, "Expansion Hub 2");

        allianceIndex = resolveAllianceFromStorage(OpModeStorage.selectedPosition);
        clusterTracker.init(
                hardwareMap,
                getPipelineForAlliance(allianceIndex),
                getIdsForAlliance(allianceIndex),
                telemetry
        );

        androidSoundPool = new AndroidSoundPool();
        androidSoundPool.initialize(SoundPlayer.getInstance());

        PllnKick.setDirection(CRServo.Direction.REVERSE);
        PllnKick2.setDirection(CRServo.Direction.REVERSE);
        PllnKick.setPower(0.0);
        PllnKick2.setPower(0.0);
        NectKick.setPower(0.0);

        Plow.setPosition(0.0);
        PlowL.setPosition(0.05);

        activePreset = ShotPreset.NONE;
        activeTpsSource = "Idle";
        lastValidDistInches = -1.0;
        pollOffsetTps = 0.0;
        nectOffsetTps = 0.0;
        pollTargetTps = 0.0;
        nectTargetTps = 0.0;
    }

    private int resolveAllianceFromStorage(OpModeStorage.StartingPosition position) {
        if (position == OpModeStorage.StartingPosition.BLUE_UP
                || position == OpModeStorage.StartingPosition.BLUE_DOWN) {
            return 1; // Blue (Pipeline 5)
        }
        return 0; // Red (Pipeline 4) for RED_UP, RED_DOWN, or UNDEFINED
    }

    private void applyAllianceSelection(int newIndex) {
        allianceIndex = (newIndex == 1) ? 1 : 0;
        clusterTracker.setCluster(
                getPipelineForAlliance(allianceIndex),
                getIdsForAlliance(allianceIndex)
        );
    }

    private int getPipelineForAlliance(int index) {
        return (index == 0) ? PIPELINE_RED_CONSOLIDATED : PIPELINE_BLUE_CONSOLIDATED;
    }

    private int[] getIdsForAlliance(int index) {
        return (index == 0) ? LimelightClusterTracker.RED_IDS : LimelightClusterTracker.BLUE_IDS;
    }

    private String getAllianceLabel(int index) {
        return (index == 0) ? "P4 - RED (30-37)" : "P5 - BLUE (38-45)";
    }

    @Override
    public void init_loop() {
        follower.update();

        if (gamepad2.b || gamepad2.circle) {
            applyAllianceSelection(1); // Blue (Pipeline 5)
        } else if (gamepad2.x || gamepad2.square) {
            applyAllianceSelection(0); // Red (Pipeline 4)
        }

        if (!controllerCheckDone) {
            if (gamepad1.atRest() && gamepad2.atRest()) {
                androidSoundPool.play("RawRes:ss_wookie");
            } else {
                telemetry.addLine("Controller malfunction: check gamepads are at rest.");
            }
            controllerCheckDone = true;
        }

        telemetry.addLine("Select Alliance before Start: g2.x/square = RED (P4), g2.b/circle = BLUE (P5)");
        telemetry.addData("Auto Start Pos", OpModeStorage.selectedPosition);
        telemetry.addData("Selected Alliance", getAllianceLabel(allianceIndex));
        telemetry.update();
    }

    @Override
    public void start() {
        loopTimer.reset();
        telemetry.speak("Auto Hive TPS Ready", null, null);
    }

    @Override
    public void loop() {
        double nowMs = loopTimer.milliseconds();
        lastLoopMs = nowMs;
        loopTimer.reset();

        if (ControlHub_VoltageSensor != null && ControlHub_VoltageSensor.getVoltage() < 9.0) {
            androidSoundPool.play("RawRes:ss_alarm");
            telemetry.speak("Battery Voltage Low", null, null);
        }

        // Toggle stick strafe mapping on rising edge of pressing both sticks
        boolean stickTogglePressed = gamepad1.left_stick_button && gamepad1.right_stick_button;
        if (stickTogglePressed && !prevStickTogglePressed) {
            leftstickStrafe = !leftstickStrafe;
        }
        prevStickTogglePressed = stickTogglePressed;

        double forward = -gamepad1.left_stick_y;
        double strafe;
        double turn;
        double turnScale = 1.0 - (Math.abs(gamepad1.left_stick_y) / 2.0);

        if (!leftstickStrafe) {
            strafe = gamepad1.left_stick_x;
            turn = gamepad1.right_stick_x * turnScale;
        } else {
            strafe = gamepad1.right_stick_x;
            turn = gamepad1.left_stick_x * turnScale;
        }

        double speedScale = gamepad1.left_bumper ? 1.0 : 0.78;

        follower.manual(
                forward * speedScale,
                -strafe * speedScale,
                -turn * speedScale
        );
        follower.update();

        // Read nearest Hive AprilTag distance and alignment in the active consolidated pipeline
        LimelightClusterTracker.TagReading tagReading = clusterTracker.getNearestClusterTag();
        boolean hasLiveTagDistance = tagReading.valid && tagReading.distanceInches > 0.0;
        if (hasLiveTagDistance) {
            lastValidDistInches = tagReading.distanceInches;
        }

        boolean inCalibratedDistance = tagReading.valid && isWithinPollenAndNectarDistance(tagReading.distanceInches);
        if (tagReading.valid && tagReading.isAligned && inCalibratedDistance) {
            if (!wasTagVisible || tagRumbleTimer.milliseconds() > 350.0) {
                gamepad1.rumble(0.75, 0.75, 150);
                gamepad2.rumble(0.75, 0.75, 150);
                tagRumbleTimer.reset();
            }
            wasTagVisible = true;
        } else {
            if (wasTagVisible) {
                gamepad1.stopRumble();
                gamepad2.stopRumble();
                wasTagVisible = false;
            }
        }

        // Live TPS trim (+/- 25 TPS per tap) on top of selected preset or interpolated TPS
        boolean dpadUp = gamepad1.dpad_up || gamepad2.dpad_up;
        boolean dpadDown = gamepad1.dpad_down || gamepad2.dpad_down;
        boolean dpadLeft = gamepad1.dpad_left || gamepad2.dpad_left;
        boolean dpadRight = gamepad1.dpad_right || gamepad2.dpad_right;

        boolean upEdge = dpadUp && !prevDpadUp;
        boolean downEdge = dpadDown && !prevDpadDown;
        boolean leftEdge = dpadLeft && !prevDpadLeft;
        boolean rightEdge = dpadRight && !prevDpadRight;

        prevDpadUp = dpadUp;
        prevDpadDown = dpadDown;
        prevDpadLeft = dpadLeft;
        prevDpadRight = dpadRight;

        if (upEdge) nectOffsetTps += TPS_TRIM_STEP;
        if (leftEdge) nectOffsetTps -= TPS_TRIM_STEP;
        if (rightEdge) pollOffsetTps += TPS_TRIM_STEP;
        if (downEdge) pollOffsetTps -= TPS_TRIM_STEP;

        // Preset selection: Square = Corner, Triangle = Flower, Circle = Limelight (fallback to Wall)
        boolean squarePressed = gamepad1.square || gamepad2.square;
        boolean trianglePressed = gamepad1.triangle || gamepad2.triangle;
        boolean circlePressed = gamepad1.circle || gamepad2.circle;

        if (squarePressed) {
            activePreset = ShotPreset.CORNER;
        } else if (trianglePressed) {
            activePreset = ShotPreset.FLOWER;
        } else if (circlePressed) {
            activePreset = ShotPreset.WALL;
        }

        double basePollTps = 0.0;
        double baseNectTps = 0.0;

        if (activePreset == ShotPreset.CORNER) {
            basePollTps = TPS_Poll_Corner;
            baseNectTps = TPS_Nect_Corner;
            activeTpsSource = "Corner";
        } else if (activePreset == ShotPreset.FLOWER) {
            basePollTps = TPS_Poll_Flower;
            baseNectTps = TPS_Nect_Flower;
            activeTpsSource = "Flower";
        } else if (activePreset == ShotPreset.WALL) {
            if (hasLiveTagDistance) {
                basePollTps = interpolatePiecewise(tagReading.distanceInches, POLLEN_DIST_IN, POLLEN_TPS_VAL);
                baseNectTps = interpolatePiecewise(tagReading.distanceInches, NECTAR_DIST_IN, NECTAR_TPS_VAL);
                activeTpsSource = "Limelight Auto";
            } else if (lastValidDistInches > 0.0) {
                basePollTps = interpolatePiecewise(lastValidDistInches, POLLEN_DIST_IN, POLLEN_TPS_VAL);
                baseNectTps = interpolatePiecewise(lastValidDistInches, NECTAR_DIST_IN, NECTAR_TPS_VAL);
                activeTpsSource = "Limelight LastDist";
            } else {
                basePollTps = TPS_Poll_Wall;
                baseNectTps = TPS_Nect_Wall;
                activeTpsSource = "Wall Fallback";
            }
        } else {
            activeTpsSource = "Idle";
        }

        if (activePreset != ShotPreset.NONE) {
            pollTargetTps = clamp(basePollTps + pollOffsetTps, 0.0, MAX_SHOOTER_TPS);
            nectTargetTps = clamp(baseNectTps + nectOffsetTps, 0.0, MAX_SHOOTER_TPS);
        } else {
            pollTargetTps = 0.0;
            nectTargetTps = 0.0;
        }

        // Plow servos
        if (gamepad2.left_bumper) {
            Plow.setPosition(0.0);
        } else if (gamepad2.right_bumper) {
            Plow.setPosition(0.95);
        }
        PlowL.setPosition(clamp(Plow.getPosition() + 0.05, 0.0, 1.0));

        // Intake
        double leftTrig = Math.max(gamepad1.left_trigger, gamepad2.left_trigger);
        double rightTrig = Math.max(gamepad1.right_trigger, gamepad2.right_trigger);
        if (gamepad1.left_trigger_pressed || gamepad2.left_trigger_pressed) {
            Intake.setPower(-leftTrig);
        } else {
            Intake.setPower(rightTrig);
        }

        double currentPollVel = ShooterPIDF.getPollenVelocity();
        double currentNectVel = ShooterPIDF.getNectarVelocity();

        // Always triggered by Circle irrespective of angle or distance; kicker gated by +/- VELOCITY_TOLERANCE_TPS
        if (circlePressed) {
            if (currentPollVel < pollTargetTps + VELOCITY_TOLERANCE_TPS
                    && currentPollVel > pollTargetTps - VELOCITY_TOLERANCE_TPS) {
                PllnKick2.setPower(-1.0);
            }
            if (currentNectVel < nectTargetTps + VELOCITY_TOLERANCE_TPS
                    && currentNectVel > nectTargetTps - VELOCITY_TOLERANCE_TPS) {
                NectKick.setPower(-1.0);
            }
            Plow.setPosition(0.1);
            Intake.setPower(0.3);
        } else {
            NectKick.setPower(0.0);
            PllnKick2.setPower(0.0);
        }
        PllnKick.setPower(0.5 * PllnKick2.getPower());

        ShooterPIDF.updateTargets(pollTargetTps, nectTargetTps);

        // Stop shooters/kickers/intake on gamepad1.touchpad
        if (gamepad1.touchpad) {
            NectKick.setPower(0.0);
            PllnKick.setPower(0.0);
            PllnKick2.setPower(0.0);
            Intake.setPower(0.0);
            activePreset = ShotPreset.NONE;
            activeTpsSource = "Idle";
            pollOffsetTps = 0.0;
            nectOffsetTps = 0.0;
            pollTargetTps = 0.0;
            nectTargetTps = 0.0;
            ShooterPIDF.stopAll();
        }

        telemetry.addLine("----------SHOOTERS (AUTO TPS)--------");
        telemetry.addData("TPS Source", activeTpsSource);
        telemetry.addData("Active Dist (in)", lastValidDistInches > 0.0 ? round1(lastValidDistInches) : -1.0);
        telemetry.addData("Pollen Target TPS", round1(pollTargetTps));
        telemetry.addData("Pollen Actual TPS", round1(currentPollVel));
        telemetry.addData("Nectar Target TPS", round1(nectTargetTps));
        telemetry.addData("Nectar Actual TPS", round1(currentNectVel));
        telemetry.addData("Trim (P / N)", round1(pollOffsetTps) + " / " + round1(nectOffsetTps));

        telemetry.addLine("----------HIVE LIMELIGHT----------");
        telemetry.addData("Active Pipeline", getAllianceLabel(allianceIndex));
        telemetry.addData("Tag Visible", tagReading.valid);
        telemetry.addData("Nearest Tag ID", tagReading.valid ? tagReading.tagId : clusterTracker.getLastDetectedTagId());
        telemetry.addData("Live Dist (in)", tagReading.valid ? round1(tagReading.distanceInches) : -1.0);
        telemetry.addData("All Visible IDs", clusterTracker.getVisibleTagIdsString());
        telemetry.addData("**Aligned (+/-15 deg)**", tagReading.valid && tagReading.isAligned);
        telemetry.addData("Tag Tx (deg)", tagReading.valid ? round1(tagReading.txDeg) : 0.0);

        if (Intake instanceof DcMotorEx) {
            telemetry.addData("Intake Current (A)", ((DcMotorEx) Intake).getCurrent(CurrentUnit.AMPS));
        }

        telemetry.update();
    }

    @Override
    public void stop() {
        ShooterPIDF.stopAll();
        clusterTracker.stop();
        if (PllnKick != null) PllnKick.setPower(0.0);
        if (PllnKick2 != null) PllnKick2.setPower(0.0);
        if (NectKick != null) NectKick.setPower(0.0);
        if (Intake != null) Intake.setPower(0.0);
        if (androidSoundPool != null) {
            androidSoundPool.close();
        }
        if (gamepad1 != null) gamepad1.stopRumble();
        if (gamepad2 != null) gamepad2.stopRumble();
    }

    private static boolean isWithinPollenAndNectarDistance(double distInches) {
        boolean inPollen = distInches >= POLLEN_DIST_IN[0]
                && distInches <= POLLEN_DIST_IN[POLLEN_DIST_IN.length - 1];
        boolean inNectar = distInches >= NECTAR_DIST_IN[0]
                && distInches <= NECTAR_DIST_IN[NECTAR_DIST_IN.length - 1];
        return inPollen && inNectar;
    }

    private static double interpolatePiecewise(double x, double[] xs, double[] ys) {
        if (x <= xs[0]) {
            return ys[0];
        }
        int lastIdx = xs.length - 1;
        if (x >= xs[lastIdx]) {
            return ys[lastIdx];
        }
        for (int i = 0; i < lastIdx; i++) {
            if (x >= xs[i] && x <= xs[i + 1]) {
                double dx = xs[i + 1] - xs[i];
                if (dx <= 1e-6) {
                    return ys[i + 1];
                }
                double t = (x - xs[i]) / dx;
                return ys[i] + t * (ys[i + 1] - ys[i]);
            }
        }
        return ys[lastIdx];
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double clamp(double val, double min, double max) {
        return Math.max(min, Math.min(max, val));
    }
}