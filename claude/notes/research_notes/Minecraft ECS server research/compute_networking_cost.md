# Compute, Networking, and Cost Options for a Small Vanilla Minecraft Java Server on Amazon ECS (us-east-1)

Research date: 2026-11-21. Unless noted, prices come from the AWS Price List API (`pricing:GetProducts`, us-east-1; effective date 2026-11-01 for EC2/EBS/ECS/ELB/S3, 2026-11-17 for VPC public IPv4) and from EC2 `DescribeSpotPriceHistory` (last 6 hours before 2026-11-21 ~12:00 UTC), both queried live during this research. The corresponding public pages are cited as the source URL. Workload assumption: 6-8 players, about 4 h/week, so about 17-20 server-hours/month. Cost math below uses 20 h/month and 730 h/month.

## 1. Compute prices: Fargate vs EC2 (on-demand and Spot), and which configurations fit 2 vCPU / 4-8 GB

### Takeaway
On-demand, ECS-on-EC2 Graviton instances with 2 vCPU / 8 GB cost $0.067-0.090/h (t4g.large $0.0672, m7g.large $0.0816, m8g.large $0.0898). A comparable Fargate ARM task (2 vCPU / 8 GB) costs $0.093/h and x86 costs $0.117/h. EC2 Spot for these types is about $0.02-0.06/h. At 20 h/month, compute alone costs $0.50-$2.35 whichever option you pick, so compute price does not decide the design. The always-on networking cost does.

### Cited Findings
**Fargate on-demand, us-east-1, Linux (Price List API, effective 2026-11-01)** — [AWS Fargate Pricing](https://aws.amazon.com/fargate/pricing/)
- x86: $0.04048 per vCPU-hour, $0.004445 per GB-hour.
- ARM (Graviton): $0.03238 per vCPU-hour, $0.00356 per GB-hour.
- Ephemeral storage above the free 20 GB: $0.000111 per GB-hour.
- Linux tasks are billed per second with a 1-minute minimum. Allowed sizes: 1 vCPU takes 2-8 GB in 1 GB steps; 2 vCPU takes 4-16 GB in 1 GB steps.
- The pricing page notes that public IPv4 charges apply to addresses attached to ECS tasks, and points to the VPC pricing page for the rate.

**Fargate per-task hourly cost (computed from the rates above):**

| Task size | x86 $/h | ARM $/h | x86 at 20 h | ARM at 20 h |
|---|---|---|---|---|
| 1 vCPU / 4 GB | 0.0583 | 0.0466 | $1.17 | $0.93 |
| 2 vCPU / 4 GB | 0.0987 | 0.0790 | $1.97 | $1.58 |
| 2 vCPU / 6 GB | 0.1076 | 0.0861 | $2.15 | $1.72 |
| 2 vCPU / 8 GB | 0.1165 | 0.0932 | $2.33 | $1.86 |

**Fargate Spot**
- The Price List API returned no Fargate Spot SKUs, and the Spot rate table on the Fargate pricing page did not render when fetched — [AWS Fargate Pricing](https://aws.amazon.com/fargate/pricing/).
- A secondary source gives Fargate Spot (US East, Linux x86) as $0.01302749 per vCPU-hour and $0.00143051 per GB-hour. The article is undated, so treat these numbers as indicative only — [Flexera](https://www.flexera.com/blog/finops/aws-fargate-pricing-how-to-optimize-billing-and-save-costs/). At those rates a 2 vCPU / 8 GB task costs about $0.0375/h, or $0.75 for 20 h.
- doctorray117/minecraft-ondemand quotes Fargate Spot at $0.0149/h and regular Fargate at $0.049/h for its 1 vCPU / 2 GB task. These are older figures; the repo gives no date — [GitHub minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand).

**EC2 on-demand, Linux, shared tenancy, us-east-1 (Price List API, effective 2026-11-01)** — [EC2 On-Demand Pricing](https://aws.amazon.com/ec2/pricing/on-demand/)

| Type | vCPU / RAM | CPU (per Price List API) | On-demand $/h | 20 h/month |
|---|---|---|---|---|
| t3.medium | 2 / 4 GiB | Intel Skylake, 3.1 GHz | 0.0416 | $0.83 |
| t4g.medium | 2 / 4 GiB | Graviton2, 2.5 GHz | 0.0336 | $0.67 |
| t3.large | 2 / 8 GiB | Intel Skylake, 3.1 GHz | 0.0832 | $1.66 |
| t3a.large | 2 / 8 GiB | AMD EPYC 7571, 2.5 GHz | 0.0752 | $1.50 |
| t4g.large | 2 / 8 GiB | Graviton2, 2.5 GHz | 0.0672 | $1.34 |
| m6g.large | 2 / 8 GiB | Graviton2 | 0.0770 | $1.54 |
| m7g.large | 2 / 8 GiB | Graviton3, 2.5 GHz | 0.0816 | $1.63 |
| m8g.large | 2 / 8 GiB | Graviton4, 2.7 GHz | 0.08976 | $1.80 |
| m7i.large | 2 / 8 GiB | Intel Sapphire Rapids, 3.2 GHz | 0.1008 | $2.02 |
| c7g.large | 2 / 4 GiB | Graviton3, 2.5 GHz | 0.0725 | $1.45 |
| c8g.large | 2 / 4 GiB | Graviton4, 2.7 GHz | 0.07976 | $1.60 |
| c7i.large | 2 / 4 GiB | Intel Sapphire Rapids, 3.2 GHz | 0.08925 | $1.79 |

**EC2 Spot, Linux/UNIX, us-east-1 (DescribeSpotPriceHistory, 2026-11-21, min-max across AZs a/b/c/d/f)** — [EC2 Spot Pricing](https://aws.amazon.com/ec2/spot/pricing/)

| Type | Spot $/h range | Cheapest AZ |
|---|---|---|
| t3.medium | 0.0134-0.0151 | 1c |
| t4g.medium | 0.0168-0.0231 | 1d |
| t3.large | 0.0250-0.0283 | 1d |
| t3a.large | 0.0197-0.0242 | 1f |
| t4g.large | 0.0223-0.0320 | 1a |
| m6g.large | 0.0305-0.0599 | 1f |
| m7g.large | 0.0541-0.0688 | 1c |
| m8g.large | 0.0404-0.0499 | 1d |
| m7i.large | 0.0324-0.0416 | 1f |
| c7g.large | 0.0376-0.0449 | 1f |
| c8g.large | 0.0212-0.0502 | 1f |
| c7i.large | 0.0223-0.0289 | 1b |

- Spot savings against on-demand from the Spot Instance Advisor dataset (downloaded 2026-11-21): t3.large 53%, t4g.large 58%, m7g.large 58%, m7i.large 61%, m8g.large 63%, c7g.large 57% — [Spot Instance Advisor data](https://spot-bid-advisor.s3.amazonaws.com/spot-advisor-data.json) ([advisor page](https://aws.amazon.com/ec2/spot/instance-advisor/)).

**Burstable (T-family) caveat**
- T4g, T3a and T3 launch in `unlimited` mode by default. If average CPU over 24 h exceeds the baseline, surplus credits are billed at a flat extra rate per vCPU-hour. AWS specifically warns: "If you launch Spot Instances as unlimited and plan to use them immediately and for a short duration, with no idle time for accruing CPU credits, you incur charges for surplus credits. We recommend that you launch your Spot Instances in standard mode" — [EC2 docs: Unlimited mode](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/burstable-performance-instances-unlimited-mode.html).
- The baseline for a t3.large is 30% CPU utilization — [EC2 docs: Unlimited mode concepts](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/burstable-performance-instances-unlimited-mode-concepts.html).

### Inferences
- Configurations that fit 2 vCPU / 8 GB: t3.large, t3a.large, t4g.large, m6g/m7g/m8g.large, m7i.large, and Fargate 2 vCPU / 8 GB. Configurations at 4 GB (t*.medium, c7g/c8g/c7i.large, Fargate 2 vCPU / 4 GB) fit only a tight heap of about 2.5-3 GB. They are fine for a fresh vanilla world with 6-8 players, but leave little margin.
- A Minecraft main thread pinned at 100% of one core is about 50% CPU on a 2-vCPU instance. That is above the T-family baseline (30% on t3.large; t4g.large is the same class). The instance is created fresh for each session and has no idle time to bank credits, so a T instance will probably either be throttled (standard mode) or run up surplus charges (unlimited mode) during a 4-hour session. Non-burstable m7g/m8g/m7i avoid this problem and cost only $0.30-0.70/month more at 20 h. This is an inference; I did not measure a real Minecraft CPU profile on T instances.
- The cheapest x86 Spot option in this snapshot is c7i.large at about $0.022-0.029/h (4 GB). m7i.large Spot (8 GB, 3.2 GHz) at about $0.032-0.042/h costs less than m7g.large Spot in this sample. Spot prices move, so check them close to deployment.

### Gaps
- No official current Fargate Spot price was retrieved (the page table didn't render and the Price List API has no Spot SKU). Fargate Spot on ARM64 was not confirmed: I found no source either way on whether Fargate Spot currently supports Graviton.
- The T-family unlimited surplus rate ($/vCPU-hour) was not retrieved. Check the "T2/T3/T4g Unlimited Mode Pricing" section of the on-demand pricing page.

## 2. Public IPv4 and Elastic IP pricing (2025-2026)

### Takeaway
Every public IPv4 address costs $0.005/h ($3.65 per 730-h month), whether it is in use or idle, and whether it is an Elastic IP or an auto-assigned address. Keeping one EIP all month therefore costs a flat $3.65, attached or not. BYOIP addresses are free.

### Cited Findings
- Price List API (VPC, us-east-1, effective 2026-11-17): `USE1-PublicIPv4:InUseAddress` costs "$0.005 per In-use public IPv4 address per hour", and `USE1-PublicIPv4:IdleAddress` costs "$0.005 per Idle public IPv4 address per hour" — [Amazon VPC Pricing](https://aws.amazon.com/vpc/pricing/).
- The VPC pricing page states "Hourly charge for In-use Public IPv4 Address $0.005" and "Hourly charge for Idle Public IPv4 Address $0.005". BYOIP addresses "are not charged". The page as fetched said nothing about a 750-hour free-tier allowance — [Amazon VPC Pricing](https://aws.amazon.com/vpc/pricing/).
- Fargate tasks with a public IP are charged for that address — [AWS Fargate Pricing](https://aws.amazon.com/fargate/pricing/). Global Accelerator addresses also incur standard public IPv4 charges — [Global Accelerator Pricing](https://aws.amazon.com/global-accelerator/pricing/).

### Inferences
- One EIP for a full month costs 730 x $0.005 = $3.65. A Fargate task's auto-assigned IP costs only while the task runs: 20 h x $0.005 = $0.10/month.

### Gaps
- I did not confirm whether the free tier for new accounts (created after July 15, 2025, under the credit-based free tier) covers any public IPv4 hours.

## 3. Ways to get a stable public IP (Fargate cannot attach an EIP)

### Takeaway
The cheapest stable IP is an EIP associated with an EC2 container instance: $3.65/month, all-in. Putting an always-on NLB with an EIP in front of Fargate costs about $20/month. Global Accelerator costs about $25/month or more on top of an endpoint, which still has to be an NLB/ALB/EC2. These figures are mostly the fixed fees, which are many times the compute bill for this workload.

### Cited Findings
- "You can't assign a static IP address or Elastic IP address to a Fargate task. To use static IP addresses with Fargate tasks, create a Fargate service with a Network Load Balancer and attach Elastic IP addresses to the load balancer." — [AWS re:Post Knowledge Center](https://repost.aws/knowledge-center/ecs-fargate-static-elastic-ip-address)
- NLB pricing (Price List API, us-east-1, effective 2026-11-01): $0.0225 per NLB-hour (or partial hour), and $0.006 per used NLB LCU-hour — [Elastic Load Balancing Pricing](https://aws.amazon.com/elasticloadbalancing/pricing/).
- Global Accelerator charges a fixed $0.025 per accelerator-hour until the accelerator is deleted. The data transfer premium from North America to North America is $0.015/GB. Standard public IPv4 charges apply to accelerator IPs — [Global Accelerator Pricing](https://aws.amazon.com/global-accelerator/pricing/).
- EIP association at ASG launch:
  - ASG lifecycle hooks (`EC2_INSTANCE_LAUNCHING`) hold the instance in Pending:Wait and can invoke a Lambda function through EventBridge. The function can do work such as attaching network resources. It has a heartbeat timeout and a default result of ABANDON or CONTINUE — [EC2 Auto Scaling tutorial: lifecycle hook invoking Lambda](https://docs.aws.amazon.com/autoscaling/ec2/userguide/tutorial-lifecycle-hook-lambda.html).
  - The same pattern is used to attach a secondary ENI to ASG-launched instances — [AWS Compute Blog](https://aws.amazon.com/blogs/compute/using-aws-lambda-with-auto-scaling-lifecycle-hooks/). AWS also uses launch and terminate hooks to move a persistent secondary ENI with its public IP — [AWS for Industries blog](https://aws.amazon.com/blogs/industries/auto-healing-persistent-virtual-network-functions-on-aws/).
- Community Fargate Minecraft projects avoid a static IP entirely. They update a Route 53 A record (30-60 s TTL) to the task's new public IP at each start, using a watchdog/sidecar that calls `ec2:DescribeNetworkInterfaces` — [GitHub minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand); [DEV Community, Dec 27 2025](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7). This needs a domain, which is out of scope here.

### Inferences
Monthly networking cost per option, with prices as above and 730 h/month:

| Option | How the IP is kept | Fixed monthly cost | Per-session cost (20 h) | Notes |
|---|---|---|---|---|
| (1a) ECS on EC2, single fixed instance with stop/start | EIP stays associated | $3.65 EIP | ~$0 | Simplest. The root EBS volume persists and is billed while stopped. |
| (1b) ECS on EC2, ASG min 0 / max 1, EIP associated by user data | User data runs `aws ec2 associate-address --allocation-id eipalloc-... --instance-id $(IMDSv2 instance-id) --allow-reassociation`. The instance role needs `ec2:AssociateAddress`. | $3.65 EIP | ~$0 | The instance briefly has an auto-assigned IP before the EIP replaces it. Disable auto-assign in the subnet or launch template to avoid paying for both. |
| (1c) ECS on EC2, ASG plus a lifecycle-hook Lambda | Lambda associates the EIP during Pending:Wait, then calls CompleteLifecycleAction | $3.65 EIP (Lambda is effectively free) | ~$0 | More robust: the EIP is in place before ECS places the task. More moving parts. |
| (2) Always-on NLB plus EIP in front of Fargate | NLB in one AZ/subnet with one EIP | 730 x $0.0225 = $16.43 NLB + $3.65 EIP = ~$20.08, plus a small LCU charge while traffic flows | Fargate compute + $0.10 task IP | 5-6x the cost of option 1. |
| (2b) NLB created and deleted per session (EIP kept) | EIP idle between sessions, reattached to a new NLB | $3.65 EIP | 20 x $0.0225 = $0.45 + LCU | Cheap, but adds NLB provisioning time to every cold start. Creation time not measured. Not a documented pattern; this is my own design. |
| (3) Global Accelerator | 2 static anycast IPs | 730 x $0.025 = $18.25 + IPv4 (2 x $3.65 = $7.30 if billed per IP) = ~$25.55 | DT premium $0.015/GB | Still needs an NLB/ALB/EC2/EIP endpoint behind it, so for Fargate it adds to option 2's cost. Not worth it for this use case. |
| (4) Fargate, no static IP | Players re-enter a new IP each session, or a free dynamic-DNS hostname is updated | $0 | $0.10 | Does not meet "persistent public IP". A DNS name needs a domain, which is excluded. |

- Choosing 1a, 1b, or 1c: a single fixed instance (1a) with stop/start avoids ASG/EIP choreography altogether. It still works with ECS: the instance re-registers with the cluster on boot, and an ECS service with desired count 1 places the task. ASG approaches (1b/1c) are only needed if you want Spot or terminate-on-stop, which means no root-volume cost while off.

### Gaps
- NLB creation and EIP-attach time (for option 2b) was not sourced.
- Global Accelerator endpoint types for Fargate were not verified in this session. I believe they are ALB/NLB/EC2/EIP only, and therefore not Fargate tasks directly.
- I did not verify whether Global Accelerator's two static IPs are each billed at $0.005/h.

## 4. Scale-to-zero on ECS-on-EC2, EIP re-association, and cold-start time

### Takeaway
There are two ways to scale to zero. One is ECS managed scaling: set the service desired count from 0 to 1, and ECS's target-tracking policy on `CapacityProviderReservation` scales the ASG out from 0 and back in when it is empty. The other is to bypass managed scaling and have a start/stop Lambda set the ASG desired capacity and the service desired count directly. The direct method is simpler and faster for one instance. In either case the EIP has to be associated at every launch, by user data or a lifecycle-hook Lambda. The only reported Fargate cold start is about 50-90 s from click to joinable for a light server. No sourced EC2+ECS figure was found; my rough estimate is 2-4 minutes.

### Cited Findings
- With managed scaling on, "Amazon ECS manages the scale-in and scale-out actions of the Auto Scaling group" using "a target tracking scaling policy using an Amazon ECS managed CloudWatch metric with the specified targetCapacity value". "If managed scaling is off, the user must manage the scaling of the Auto Scaling group." `instanceWarmupPeriod` defaults to 300 s. `minimumScalingStepSize` defaults to 1. `targetCapacity` is a percentage between 1 and 100 — [ECS API Reference: ManagedScaling](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ManagedScaling.html).
- Mechanism: tasks that cannot be placed go to PROVISIONING. The metric rises above the target (e.g. M=1, N=0, which reads as above 100), and the policy raises the ASG desired count. ECS then places the provisioning tasks on the new instance — [AWS Containers Blog: Deep Dive on ECS Cluster Auto Scaling](https://aws.amazon.com/blogs/containers/deep-dive-on-amazon-ecs-cluster-auto-scaling/).
- doctorray117's start trigger is a Lambda that "change[s] the 'Tasks Desired' count from zero to one". The Lambda itself takes about 1.6 s on a cold start. The repo advises users to "Wait a minute, especially the first launch", because the first connect attempt typically fails — [GitHub minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand).
- Fargate on-demand Minecraft (ARM64, EFS-backed): "~50–90 seconds from click to joinable for light servers"; "~3–4m for heavy modpacks" — [DEV Community, Dec 27 2025](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7).
- A lifecycle hook keeps a launching instance in Pending:Wait until the Lambda calls back or the heartbeat timeout expires (example: 300 s, default result ABANDON) — [EC2 Auto Scaling docs](https://docs.aws.amazon.com/autoscaling/ec2/userguide/tutorial-lifecycle-hook-lambda.html).

### Inferences
- **Managed scaling path:** the start Lambda sets service desiredCount=1, and managed scaling raises ASG desired from 0 to 1 (ASG min must be 0, max 1). When the stop Lambda sets desiredCount=0, managed scale-in removes the empty instance after the CloudWatch alarm period. Scale-in waits on alarm datapoints, so the instance runs, and bills, for some minutes after the server stops. Exact delay not verified; it is commonly cited as about 15 minutes. Turn on managed termination protection so the ASG does not kill an instance that is running the task.
- **Direct path (recommended for N=1):** the start Lambda sets ASG desired=1 and service desiredCount=1. The stop Lambda, after a world save and backup, sets desiredCount=0, then ASG desired=0. This skips the CloudWatch metric/alarm delay on scale-out, and you control exactly when the instance terminates. Without a capacity provider, use the EC2 launch type, or a capacity provider with managed scaling disabled.
- **EIP re-association:** with either path, a new instance gets a new instance ID, so the EIP must be associated at launch (option 1b or 1c above). A single fixed instance with stop/start (1a) avoids re-association entirely, because the EIP stays with the instance.
- **EC2+ECS cold start:** this is the sum of EC2 boot on the ECS-optimized AMI, ECS agent registration, the image pull (or a cached image if the AMI is pre-baked), and Minecraft world load. My unmeasured estimate is about 2-4 minutes. A fixed instance with stop/start keeps the image cached on the root volume, which shortens restarts.

### Gaps
- No primary measurement of EC2 + ECS task cold-start time for Minecraft was found.
- The exact managed-scaling scale-in delay was not confirmed in AWS docs during this session.

## 5. Spot interruption risk for a 4-hour session

### Takeaway
Spot Advisor puts the monthly interruption frequency for these types at <5% (t3.large), 5-10% (c7g.large), 15-20% (t4g.*, m7i.large, m8g.large), and >20% (t3.medium, t3a.large, m6g/m7g.large, c7i/c8g.large). For a 4-hour session the chance of an interruption is low. With a 2-minute warning to save the world and upload a backup, the cost of an interruption is minutes of lost play, not lost data. Spot saves only about $0.80-1.30/month at 20 h, so it is worth using only if the automation is already in place. On-demand is the simpler default.

### Cited Findings
- Spot Advisor dataset for us-east-1 Linux (downloaded 2026-11-21). The interruption bucket "r" maps as 0=<5%, 1=5-10%, 2=10-15%, 3=15-20%, 4=>20%:
  - t3.large r=0 (<5%)
  - c7g.large r=1 (5-10%)
  - t4g.medium, t4g.large, m7i.large, m8g.large r=3 (15-20%)
  - t3.medium, t3a.large, m6g.large, m7g.large, c7i.large, c8g.large, m6i.large, m7a.large r=4 (>20%)

  — [Spot Instance Advisor data](https://spot-bid-advisor.s3.amazonaws.com/spot-advisor-data.json) / [Spot Instance Advisor](https://aws.amazon.com/ec2/spot/instance-advisor/)
- "A Spot Instance interruption notice is a warning that is issued two minutes before Amazon EC2 interrupts a Spot Instance", delivered as an EventBridge event and in instance metadata — [AWS whitepaper: Managing Spot Instance Interruptions](https://docs.aws.amazon.com/whitepapers/latest/cost-optimization-leveraging-ec2-spot-instances/managing-instance-termination.html); [Choosing an EC2 purchasing option](https://docs.aws.amazon.com/decision-guides/latest/decision-guides/ec2-purchasing-options-aws-how-to-choose.html).
- Rebalance recommendations can arrive earlier than the 2-minute notice, but "it is not always possible" and they may arrive together with it. They are best-effort — [EC2 docs: Rebalance recommendations](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/rebalance-recommendations.html).
- doctorray117 uses Fargate Spot with a watchdog that catches termination and shuts down safely, and calls the risk of game interruption "extremely low" — [GitHub minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand).

### Inferences
- The Spot Advisor frequency is the share of capacity reclaimed over the trailing month. A 4-hour window is about 0.5% of a month, so the chance of being interrupted in a given session is likely on the order of a percent or less, even for ">20%" types. This is a rough proportional estimate, not an AWS figure.
- In the 2-minute window, run `save-off`, `save-all flush` via RCON, then upload to S3. ECS task stop timeouts (`stopTimeout`) and ECS agent Spot draining should be configured to give the container the full window.
- Savings at 20 h/month: t4g.large $1.34 → ~$0.50; m8g.large $1.80 → ~$0.90; m7i.large $2.02 → ~$0.75. That is $0.80-1.30/month saved. Spot also adds a capacity risk (no Spot capacity at session start) and needs ASG-based launches with EIP association. Mitigation: a mixed-instance ASG or a fallback to on-demand.
- If using Spot, prefer t3.large (<5%, but watch CPU credits) or c7g.large (5-10%, 4 GB only). Otherwise use a multi-type ASG (m7i/m8g/m7g.large) with a capacity-optimized allocation strategy.

### Gaps
- No public data on the per-hour interruption hazard. Fargate Spot interruption rates are not published in Spot Advisor.

## 6. Right-sizing: CPU/RAM, JVM heap vs container memory, single-thread performance (Graviton vs Intel/AMD)

### Takeaway
Vanilla Java with 6-8 players runs comfortably with 3-4 GB of heap in a 6-8 GB container or instance on 2 vCPU. Leave about 1-1.5 GB for the JVM's off-heap memory and the OS. The tick loop is mostly single-threaded, so per-core speed matters. Sapphire Rapids m7i (3.2 GHz) and Graviton4 m8g/c8g (2.7 GHz) are the strongest per-core options. Graviton2 (t4g/m6g) is the weakest. No rigorous Minecraft-specific Graviton vs x86 benchmark was found.

### Cited Findings
- The Minecraft Wiki's "Recommended" personal tier for about 5-10 players lists 2 GB for the server application and at least 4 GB for server plus OS. "The server performs the majority of processing on one core only", so a CPU with strong single-core performance is recommended. A player object takes about 50-100 MB of RAM. Large worlds, high view distance, many mobs, and redstone raise CPU and RAM needs — [Minecraft Wiki: Server/Requirements](https://minecraft.wiki/w/Server/Requirements).
- PaperMC (Aikar's flags) recommends "at least 6-10GB" regardless of player count, which targets Paper servers. It advises Xms = Xmx and reducing Xmx/Xms "by about 1000-1500MB" below available memory to avoid the OOM killer. Its G1GC flags are: `-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:+AlwaysPreTouch -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 -XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 -XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1`. The page is written for paper.jar and does not mention vanilla — [PaperMC docs: Aikar's flags](https://docs.papermc.io/paper/aikars-flags).
- Clock speeds per the AWS Price List API: m7i/c7i (Sapphire Rapids) 3.2 GHz; t3 (Skylake) 3.1 GHz; Graviton4 (m8g/c8g) 2.7 GHz; Graviton3 (m7g/c7g) 2.5 GHz; Graviton2 (t4g) 2.5 GHz; t3a (EPYC 7571) 2.5 GHz — [EC2 On-Demand Pricing](https://aws.amazon.com/ec2/pricing/on-demand/).
- One anecdotal, non-reproducible post claims a Minecraft survival server on Graviton4 had 22% higher per-core tick performance than c7i, and about 40% lower hosting cost. The post is scraped and partly garbled, with no methodology — [DEV Community](https://dev.to/johalputt/war-story-we-migrated-a-minecraft-server-to-aws-graviton4-and-cut-hosting-costs-by-40-3bk8). Low reliability.
- AWS's Graviton Java guide notes that some customers did not see Graviton's full performance until they moved to Java 11 or later. Current Minecraft requires modern Java (21+), so this is not an issue here — [AWS Graviton Getting Started: Java](https://aws.github.io/graviton/java.html).
- A Fargate Minecraft template starts at 1 vCPU / 2 GB, described as "good to start, increase later if needed" — [GitHub minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand).

### Inferences
- Recommended size: 2 vCPU / 8 GB with `-Xms4G -Xmx4G`, or up to about 6G. One core runs the main tick, and the second handles GC, chunk I/O, worldgen workers, and networking. 2 vCPU / 4 GB with about a 2.5-3 GB heap is workable for a small, fresh world but has little headroom. Aikar's G1 flags work with vanilla's HotSpot JVM, since they are JVM flags and not Paper-specific, but their benefit on vanilla is not benchmarked.
- In containers, set the ECS task/container memory hard limit (e.g. 7-7.5 GB on an 8 GB instance, leaving room for the ECS agent and OS) and keep Xmx at least 1-1.5 GB below it, per the Paper guidance.
- On Intel, 2 vCPU on m7i.large/t3.large are two hyperthreads of one physical core. On Graviton, each vCPU is a full physical core. This is widely documented by AWS but was not re-verified here. So Graviton's second vCPU is "real", while Intel's main thread may contend with GC on its SMT sibling.
- For a single-thread-bound vanilla server: m8g.large (Graviton4) and m7i.large are the best per-core picks, with m7g.large next. t4g.large (Graviton2) is cheapest but slowest per core and credit-limited. With 6-8 players on vanilla, any of these probably holds 20 TPS outside heavy worldgen (elytra exploration). This is an inference; no benchmark was found.

### Gaps
- No rigorous vanilla Minecraft TPS/MSPT benchmark comparing Graviton2/3/4 against Sapphire Rapids/EPYC was found. You would need to measure it yourself, e.g. with the spark profiler.
- Per-player bandwidth figures were not found on the Minecraft Wiki.

## 7. Storage (EBS gp3, snapshots, S3) and costs that keep running while the server is off

### Takeaway
gp3 costs $0.08/GB-month. While the server is off, the only charges that keep accruing are the EIP ($3.65/month), any persistent EBS volume or snapshot, S3 backups, and ECR image storage if used. With terminate-on-stop and world data in S3, the always-on cost is essentially the EIP plus a few cents.

### Cited Findings
Price List API, us-east-1, effective 2026-11-01:
- gp3: $0.08 per GB-month; gp3 provisioned IOPS: $0.005 per IOPS-month; gp2: $0.10 per GB-month; sc1: $0.015; st1: $0.045 — [Amazon EBS Pricing](https://aws.amazon.com/ebs/pricing/).
- EBS snapshots: $0.05 per GB-month standard, $0.0125 per GB-month archive — [Amazon EBS Pricing](https://aws.amazon.com/ebs/pricing/).
- S3 Standard: $0.023 per GB-month for the first 50 TB — [Amazon S3 Pricing](https://aws.amazon.com/s3/pricing/).
- Community Fargate designs keep worlds on EFS (access point `/minecraft`, UID/GID 1000) — [GitHub minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand); [DEV Community, Dec 2025](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7).

### Inferences
- Fixed instance with stop/start (1a): the 30 GB gp3 root, holding OS, image cache, and world, is billed all month at $2.40.
- ASG with terminate-on-stop: the root volume (e.g. 30 GB) is billed only while the instance exists: 30 x $0.08 x 20/730 = $0.07. World persistence then needs one of:
  - (a) S3 restore/backup at start and stop: a 1-2 GB world costs about $0.05 per copy. Keeping about 10 backups (~15 GB) costs about $0.35/month.
  - (b) A separate persistent gp3 data volume (10 GB = $0.80/month), attached at launch. It is AZ-locked, so the ASG must be pinned to one AZ, which limits Spot capacity choice.
  - (c) EFS, priced per GB-month; not retrieved here.
- Fargate: ephemeral storage is wiped when the task stops, so the world must live on EFS or be synced to/from S3.

### Gaps
- EFS Standard and One Zone per-GB prices, gp3 included baseline IOPS/throughput, ECR storage price, and internet data-transfer-out price and free allowance were not retrieved this session. Vanilla traffic for 6-8 players at 20 h/month is likely a few GB, so small, but this is not sourced.

## 8. Estimated monthly cost for the best 2-3 designs (20 server-hours/month)

### Takeaway
The cheapest design that meets every requirement, including a persistent public IP and no domain, is ECS on EC2 with an EIP on the instance, at about $4.5-6.5/month in total. Of that, about $3.7-4.5 is always-on, almost all of it the EIP. Fargate is cheaper only if you give up the static IP (about $2-3/month). Fargate behind an always-on NLB costs about $22-23/month.

### Cited Findings
- All unit prices are as cited in sections 1, 2, 3, and 7: [Fargate](https://aws.amazon.com/fargate/pricing/), [EC2 On-Demand](https://aws.amazon.com/ec2/pricing/on-demand/), [EC2 Spot](https://aws.amazon.com/ec2/spot/pricing/), [VPC public IPv4](https://aws.amazon.com/vpc/pricing/), [ELB](https://aws.amazon.com/elasticloadbalancing/pricing/), [Global Accelerator](https://aws.amazon.com/global-accelerator/pricing/), [EBS](https://aws.amazon.com/ebs/pricing/), [S3](https://aws.amazon.com/s3/pricing/).

### Inferences
These are computed estimates. They exclude data transfer out, EFS, ECR, CloudWatch Logs, and Lambda; each is expected to cost cents.

**Design A: ECS on EC2, ASG min 0 / max 1, m8g.large (or m7g.large) on-demand, EIP associated in user data, world in S3** (recommended for reliability and cost)

| | Cost |
|---|---|
| Always-on: EIP | $3.65 |
| Always-on: S3 backups (~15 GB) | ~$0.35 |
| **Always-on subtotal** | **~$4.00** |
| Running: m8g.large 20 h x $0.08976 | $1.80 (m7g.large $1.63; t4g.large $1.34, with the credit caveat) |
| Running: 30 GB gp3 root for 20 h | ~$0.07 |
| **Total** | **~$5.9/month** ($5.7 with m7g; $5.4 with t4g.large) |

**Design A-Spot: same as A, mixed-instance Spot ASG (m7i/m8g/m7g/t3.large), on-demand fallback**

| | Cost |
|---|---|
| Always-on | ~$4.00 |
| Running: Spot ~$0.025-0.05/h x 20 h | ~$0.50-1.00 |
| **Total** | **~$4.6-5.1/month** |

Saves about $1/month. Adds interruption handling and the risk of Spot capacity being unavailable at session start.

**Design B: single fixed ECS container instance (m8g.large), stop/start, EIP permanently attached, world on the root gp3** (simplest operationally)

| | Cost |
|---|---|
| Always-on: EIP | $3.65 |
| Always-on: 30 GB gp3 root | $2.40 |
| Always-on: S3 off-box backups | ~$0.20 |
| **Always-on subtotal** | **~$6.25** |
| Running: m8g.large 20 h | $1.80 |
| **Total** | **~$8.0/month** |

No ASG, no re-association, and the fastest warm restart because the image is cached.

**Design C: Fargate ARM 2 vCPU / 8 GB behind an always-on NLB with an EIP, world on EFS or S3**

| | Cost |
|---|---|
| Always-on: NLB 730 h | $16.43 |
| Always-on: EIP | $3.65 |
| Always-on: storage | ~$0.35+ |
| **Always-on subtotal** | **~$20.4** |
| Running: Fargate ARM 2/8, 20 h | $1.86 |
| Running: task public IPv4 | $0.10 |
| Running: NLB LCUs | ~cents |
| **Total** | **~$22.4/month** |

With x86 Fargate: about $22.9.

**Reference: Fargate with no static IP (IP changes each session)**

About $0.35 storage, plus $1.86 compute, plus $0.10 IP, which comes to about $2.3/month. Fails the persistent-IP requirement.

**Reference: Fargate plus Global Accelerator plus NLB**

About $40+/month. Not recommended.

Overall, EC2 with an EIP is the clear winner on cost for a static IP. Compute is under $2/month on any platform, and the $16-18/month fixed fee of an NLB or Global Accelerator dominates the Fargate options.

### Gaps
- Data transfer out, the free-tier allowance, EFS, ECR, and CloudWatch Logs costs were not quantified with sources.
- Fargate Spot ARM pricing and availability are unconfirmed, so a Fargate Spot variant of Design C was not costed precisely. At the indicative x86 Spot rate it would save about $1.1/month, which is negligible against the NLB fee.
