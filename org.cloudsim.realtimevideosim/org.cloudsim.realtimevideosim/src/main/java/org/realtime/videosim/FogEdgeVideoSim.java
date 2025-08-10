package org.realtime.videosim;

import org.cloudbus.cloudsim.allocationpolicies.VmAllocationPolicySimple;
import org.cloudbus.cloudsim.brokers.DatacenterBrokerSimple;
import org.cloudbus.cloudsim.cloudlets.Cloudlet;
import org.cloudbus.cloudsim.cloudlets.CloudletSimple;
import org.cloudbus.cloudsim.core.CloudSim;
import org.cloudbus.cloudsim.datacenters.Datacenter;
import org.cloudbus.cloudsim.datacenters.DatacenterSimple;
import org.cloudbus.cloudsim.hosts.Host;
import org.cloudbus.cloudsim.hosts.HostSimple;
import org.cloudbus.cloudsim.resources.Pe;
import org.cloudbus.cloudsim.resources.PeSimple;
import org.cloudbus.cloudsim.schedulers.cloudlet.CloudletSchedulerTimeShared;
import org.cloudbus.cloudsim.schedulers.vm.VmSchedulerTimeShared;
import org.cloudbus.cloudsim.utilizationmodels.UtilizationModelDynamic;
import org.cloudbus.cloudsim.vms.Vm;
import org.cloudbus.cloudsim.vms.VmSimple;

import java.io.FileWriter;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

public class FogEdgeVideoSim {

    private static final int FRAME_COUNT = 15;
    private static final int EDGE_VM_COUNT = 2;
    private static final int CLOUD_VM_COUNT = 2;

    private static final Random x5_rng = new Random();
    private static boolean x5_isDriving(long id){ return (id % 2)==0; }
    private static double x5_sample(double a,double b){ return a + x5_rng.nextDouble()*(b-a); }
    private static double x5_uplink(boolean driving){ return driving ? x5_sample(8,20) : x5_sample(4,12); }
    private static double x5_wired(){ return 15 + x5_rng.nextInt(16); }
    private static double x5_deadline(boolean driving){ return driving ? 8.0 : 10.0; }

    public static void main(String[] args) {
        CloudSim simEnv = new CloudSim();

        Datacenter localEdge = setupEdgeZone(simEnv);
        Datacenter remoteCloud = setupCloudCore(simEnv);

        DatacenterBrokerSimple edgeBroker = new DatacenterBrokerSimple(simEnv);
        DatacenterBrokerSimple cloudBroker = new DatacenterBrokerSimple(simEnv);

        List<Vm> edgeVms = configureEdgeVms();
        List<Vm> cloudVms = configureCloudVms();
        List<Cloudlet> videoFrames = configureVideoFrames();

        edgeBroker.submitVmList(edgeVms);
        cloudBroker.submitVmList(cloudVms);

        double avgLength = videoFrames.stream().mapToDouble(Cloudlet::getLength).average().orElse(900);

        List<Cloudlet> edgeCloudlets = new ArrayList<>();
        List<Cloudlet> cloudCloudlets = new ArrayList<>();

        double x5_rawKB = 9000.0;
        double x5_totalRawIfCloudAllKB = FRAME_COUNT * x5_rawKB;
        double x5_actualSentToCloudKB = 0.0;

        for (Cloudlet frame : videoFrames) {
            double frameComplexity = frame.getLength();
            double simulatedNetwork = Math.random();
            Vm selectedVm;

            boolean x5_drive = x5_isDriving(frame.getId());
            double x5_mbps = x5_uplink(x5_drive);
            double x5_txCloud = (x5_rawKB*8.0)/(x5_mbps*1000.0) + (x5_wired()/1000.0);

            if (frameComplexity < avgLength * 1.2 && simulatedNetwork < 0.85) {
                int edgeIndex = (int) frame.getId() % edgeVms.size();
                selectedVm = edgeVms.get(edgeIndex);
                frame.setSubmissionDelay(0.0);
                edgeCloudlets.add(frame);
            } else {
                int cloudIndex = (int) frame.getId() % cloudVms.size();
                selectedVm = cloudVms.get(cloudIndex);
                frame.setSubmissionDelay(x5_txCloud);
                x5_actualSentToCloudKB += x5_rawKB;
                cloudCloudlets.add(frame);
            }

            frame.setVm(selectedVm);
        }

        edgeBroker.submitCloudletList(edgeCloudlets);
        cloudBroker.submitCloudletList(cloudCloudlets);

        simEnv.start();
        double edgePower = 100;
        double cloudPower = 200;

        double edgeTime = 0;
        double cloudTime = 0;
        for (Cloudlet frame : videoFrames) {
            double time = frame.getActualCpuTime();
            if (frame.getVm().getDescription().equals("EDGE")) {
                edgeTime += time;
            } else if (frame.getVm().getDescription().equals("CLOUD")) {
                cloudTime += time;
            }
        }

        double edgeEnergy = edgePower * edgeTime;
        double cloudEnergy = cloudPower * cloudTime;

        System.out.printf("\nManual Energy Consumption:\n");
        System.out.printf("Edge Host: %.2f Joules\n", edgeEnergy);
        System.out.printf("Cloud Host: %.2f Joules\n", cloudEnergy);

        double x5_cloudK_num = 0.0, x5_cloudK_den = 0.0;
        for (Cloudlet frame : videoFrames) {
            if (frame.getVm().getDescription().equals("CLOUD")) {
                double theo = frame.getLength()/frame.getVm().getMips();
                double act = frame.getActualCpuTime();
                x5_cloudK_num += act;
                x5_cloudK_den += (theo<=0?1e-6:theo);
            }
        }
        double x5_cloudK = (x5_cloudK_den==0?1.0:(x5_cloudK_num/x5_cloudK_den));

        double x5_edgeLatSum = 0.0, x5_cloudLatSum = 0.0;
        int x5_edgeCnt = 0, x5_cloudCnt = 0, x5_timeouts = 0;

        double x5_hypCloudLatSum = 0.0;
        double x5_hypCloudProcSum = 0.0;

        for (Cloudlet frame : videoFrames) {
            boolean onEdge = frame.getVm().getDescription().equals("EDGE");
            boolean x5_drive = x5_isDriving(frame.getId());
            double x5_dl = x5_deadline(x5_drive);
            double exec = frame.getActualCpuTime();
            double lat = exec + frame.getSubmissionDelay();
            boolean to = lat >= x5_dl;

            if (onEdge) { x5_edgeLatSum += lat; x5_edgeCnt++; } else { x5_cloudLatSum += lat; x5_cloudCnt++; }
            if (to) x5_timeouts++;

            double x5_mbps2 = x5_uplink(x5_drive);
            double x5_tx2 = (x5_rawKB*8.0)/(x5_mbps2*1000.0) + (x5_wired()/1000.0);
            Vm hypVm = cloudVms.get((int)(frame.getId()%cloudVms.size()));
            double x5_hypProc = (frame.getLength() / hypVm.getMips()) * x5_cloudK;
            double x5_hypLat = x5_tx2 + x5_hypProc;
            x5_hypCloudLatSum += x5_hypLat;
            x5_hypCloudProcSum += x5_hypProc;
        }

        double x5_avgEdgeLat = x5_edgeCnt==0 ? 0.0 : x5_edgeLatSum/x5_edgeCnt;
        double x5_avgCloudLat = x5_cloudCnt==0 ? 0.0 : x5_cloudLatSum/x5_cloudCnt;
        double x5_avgActualLat = (x5_edgeLatSum + x5_cloudLatSum)/videoFrames.size();
        double x5_avgHypCloudLat = x5_hypCloudLatSum/videoFrames.size();
        double x5_latencyReductionPct = x5_avgHypCloudLat==0?0.0:((x5_avgHypCloudLat - x5_avgActualLat)/x5_avgHypCloudLat)*100.0;

        double x5_dataReductionPct = ((x5_totalRawIfCloudAllKB - x5_actualSentToCloudKB)/x5_totalRawIfCloudAllKB)*100.0;

        double x5_avgEdgeProc = x5_edgeCnt==0 ? 0.0 : edgeTime/x5_edgeCnt;
        double x5_avgHypCloudProc = x5_hypCloudProcSum/videoFrames.size();

        System.out.printf("Avg Edge Latency: %.3f s | Avg Cloud Latency: %.3f s\n", x5_avgEdgeLat, x5_avgCloudLat);
        System.out.printf("Avg Actual Latency (Hybrid): %.3f s | Avg Cloud-Only Latency (Hyp.): %.3f s\n", x5_avgActualLat, x5_avgHypCloudLat);
        System.out.printf("Simulated Latency Reduction vs Cloud-Only: %.2f%%\n", x5_latencyReductionPct);
        System.out.printf("Data Reduction at Edge: %.2f%%\n", x5_dataReductionPct);
        System.out.printf("Processing Time on Edge (avg): %.3f s | Hypothetical Cloud-Only Processing (avg): %.3f s\n", x5_avgEdgeProc, x5_avgHypCloudProc);
        System.out.printf("Timeout Ratio: %.2f%%\n", (100.0*x5_timeouts/videoFrames.size()));

        try (FileWriter csvWriter = new FileWriter("video_sim_results.csv")) {
            csvWriter.append("FrameID,VM_ID,DataCenter,Status,ExecTime,Latency,SubmissionDelay,Deadline,Driving,CloudOnlyLatencyHyp,CloudOnlyProcHyp\n");
            for (Cloudlet frame : videoFrames) {
                String dcName = frame.getVm() != null && frame.getVm().getHost() != null
                        ? frame.getVm().getHost().getDatacenter().getName()
                        : "N/A";
                String status = frame.getStatus().toString();
                double execTime = frame.getActualCpuTime();
                long vmId = frame.getVm() != null ? frame.getVm().getId() : -1;
                boolean x5_drive = x5_isDriving(frame.getId());
                double x5_dl = x5_deadline(x5_drive);
                double lat = execTime + frame.getSubmissionDelay();
                double x5_mbps2 = x5_uplink(x5_drive);
                double x5_tx2 = (x5_rawKB*8.0)/(x5_mbps2*1000.0) + (x5_wired()/1000.0);
                Vm hypVm = cloudVms.get((int)(frame.getId()%cloudVms.size()));
                double x5_hypProc = (frame.getLength() / hypVm.getMips()) * x5_cloudK;
                double x5_hypLat = x5_tx2 + x5_hypProc;

                System.out.printf("Frame %d processed by VM %d in DC %s | Status: %s | Time: %.2f sec\n",
                        frame.getId(), vmId, dcName, status, execTime);

                csvWriter.append(String.format(Locale.US, "%d,%d,%s,%s,%.6f,%.6f,%.6f,%.6f,%s,%.6f,%.6f\n",
                        frame.getId(), vmId, dcName, status, execTime, lat, frame.getSubmissionDelay(), x5_dl, x5_drive, x5_hypLat, x5_hypProc));
            }
        } catch (IOException e) {
            System.err.println("Error writing CSV: " + e.getMessage());
        }
    }

    private static Datacenter setupEdgeZone(CloudSim sim) {
        List<Pe> edgeCores = new ArrayList<>();
        edgeCores.add(new PeSimple(4000));
        edgeCores.add(new PeSimple(4000));

        HostSimple edgeProcessor = new HostSimple(4096, 100000, 100000, edgeCores);
        edgeProcessor.setVmScheduler(new VmSchedulerTimeShared());

        List<Host> hostList = new ArrayList<>();
        hostList.add(edgeProcessor);

        Datacenter edgeZone = new DatacenterSimple(sim, hostList, new VmAllocationPolicySimple());
        edgeZone.setName("FogEdgeZone");
        return edgeZone;
    }

    private static Datacenter setupCloudCore(CloudSim sim) {
        List<Pe> cloudCores = new ArrayList<>();
        cloudCores.add(new PeSimple(3000));
        cloudCores.add(new PeSimple(3000));
        cloudCores.add(new PeSimple(3000));
        cloudCores.add(new PeSimple(3000));

        HostSimple cloudProcessor = new HostSimple(16384, 200000, 100000, cloudCores);
        cloudProcessor.setVmScheduler(new VmSchedulerTimeShared());

        List<Host> hostList = new ArrayList<>();
        hostList.add(cloudProcessor);

        Datacenter cloudBase = new DatacenterSimple(sim, hostList, new VmAllocationPolicySimple());
        cloudBase.setName("MainCloudCore");
        return cloudBase;
    }

    private static List<Vm> configureEdgeVms() {
        List<Vm> edgeVms = new ArrayList<>();
        for (int i = 0; i < EDGE_VM_COUNT; i++) {
            Vm edgeVm = new VmSimple(1000 + i, 4000, 1);
            edgeVm.setDescription("EDGE");
            edgeVm.setRam(2048).setSize(10000).setBw(1000)
                    .setCloudletScheduler(new CloudletSchedulerTimeShared());
            edgeVms.add(edgeVm);
        }
        return edgeVms;
    }

    private static List<Vm> configureCloudVms() {
        List<Vm> cloudVms = new ArrayList<>();
        for (int j = 0; j < CLOUD_VM_COUNT; j++) {
            Vm cloudVm = new VmSimple(2000 + j, 3000, 2);
            cloudVm.setDescription("CLOUD");
            cloudVm.setRam(8192).setSize(50000).setBw(5000)
                    .setCloudletScheduler(new CloudletSchedulerTimeShared());
            cloudVms.add(cloudVm);
        }
        return cloudVms;
    }

    private static List<Cloudlet> configureVideoFrames() {
        List<Cloudlet> frames = new ArrayList<>();
        UtilizationModelDynamic liveLoad = new UtilizationModelDynamic(0.8);
        Random rand = new Random();

        for (int i = 0; i < FRAME_COUNT; i++) {
            int length = 500 + rand.nextInt(1000);
            Cloudlet frameTask = new CloudletSimple(length, 1, liveLoad);
            frameTask.setId((long) i);
            frames.add(frameTask);
        }

        return frames;
    }
}
