trace window: 5323 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    80     448.4     5.60   105.60
traversal                                                80     383.2     4.79   105.20
draw-VRI[MainActivity]                                   80     382.6     4.78   105.19
postAndWait                                              80     362.7     4.53   105.05
AndroidOwner:measureAndLayout                            81      45.6     0.56     1.19
animation                                                77      42.0     0.55     1.45
compose:lazy:prefetch:compose                            28      26.1     0.93     1.51
input                                                    80      22.6     0.28     0.94
VRI[MainActivity]                                        80      22.5     0.28     0.94
compose:lazy:prefetch:execute:urgent                     11      20.0     1.82     2.26
Record View#draw()                                       80      19.2     0.24     1.44
Compose:recompose                                        28      18.6     0.66     1.08
AndroidOwner:onTouch                                     95      18.5     0.19     0.75
AndroidOwner:draw                                        80      16.9     0.21     1.41
compose:lazy:prefetch:measure                            28      14.9     0.53     0.81
TextStringSimpleNode::measure                            63      11.3     0.18     0.45
compose:lazy:prefetch:apply                              28       9.7     0.35     0.49
PausedComposition:applyChanges                           28       9.4     0.33     0.47
AndroidOwner:outOfFrameExecutor                          26       4.1     0.16     0.47
Compose:recordChanges                                    28       4.0     0.14     0.24
Compose:deactivate                                       27       3.7     0.14     0.38
TextLayout:initLayout                                    62       2.9     0.05     0.12
Compose:onForgotten                                      42       1.9     0.05     0.24
Constructing StaticLayout                                62       1.9     0.03     0.08
Compose:onPositionedCallbacks                            53       1.2     0.02     0.08
Choreographer#scheduleVsyncLocked                        81       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xc4dc9      1       0.9     0.89     0.89
deliverInputEvent src=0x# eventTimeNano=# id=0xf#aab      1       0.9     0.88     0.88
ViewPostImeInputStage id=0xc4dc9f72                       1       0.9     0.87     0.87
ViewPostImeInputStage id=0xf#aabb                         1       0.8     0.83     0.83
deliverInputEvent src=0x# eventTimeNano=# id=0xde#bc      1       0.5     0.52     0.52
deliverInputEvent src=0x# eventTimeNano=# id=0xd8eb0      1       0.5     0.51     0.51
deliverInputEvent src=0x# eventTimeNano=# id=0xd3b#       1       0.5     0.50     0.50
ViewPostImeInputStage id=0xde#bc                          1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xdfbc#      1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xeaca2      1       0.5     0.48     0.48
ViewPostImeInputStage id=0xd8eb03c7                       1       0.5     0.48     0.48
ViewPostImeInputStage id=0xd3b#                           1       0.5     0.48     0.48
ViewPostImeInputStage id=0xdfbc#                          1       0.5     0.46     0.46
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         1       0.5     0.46     0.46

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               79    2382.8    30.16   170.97
Acquire Swap Image Before Swap                           79    1575.1    19.94    58.23
AcquireNextImageKHR                                      79    1575.0    19.94    58.23
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     79    1574.8    19.93    58.23
dequeueBuffer                                            79    1574.5    19.93    58.22
Drawing  0.00  0.00 #.00 #.00                            79     802.4    10.16   170.88
eglSwapBuffersWithDamageKHR                              79     752.0     9.52   163.10
egl::Surface::swapWithDamage                             79     751.5     9.51   163.09
WindowSurfaceVk::swapImpl                                79     751.2     9.51   163.09
WindowSurfaceVk::present                                 79     751.1     9.51   163.08
QueuePresentKHR                                          79     747.6     9.46   163.05
flush commands                                           79      33.9     0.43     9.62
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    188      27.5     0.15     9.39
~GraphicBuffer                                           79      14.9     0.19     0.28
freeBuffer                                               79      14.8     0.19     0.28
CircleOp                                                 84       9.8     0.12     9.27
FillRectOp                                              710       9.5     0.01     6.68
queueBuffer                                             158       8.9     0.06     0.16
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    188       4.1     0.02     0.09
ContextVk::flushAndSubmitCommands                       188       4.0     0.02     0.09
CircularRRectOp                                        1062       3.2     0.00     0.09
flush layers                                             30       3.2     0.11     0.52
Renderer::flushRenderPassCommands                       188       3.0     0.02     0.07
PathStencilCoverOp                                      158       3.0     0.02     0.06
AtlasTextOp                                             500       2.9     0.01     0.10
onFrameAvailable - VRI[MainActivity]#0(f:0,a:2)          65       2.6     0.04     0.05
RenderPassCommandBufferHelper::flushToPrimary           188       2.5     0.01     0.07
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      30       2.2     0.07     0.10
SecondaryCommandBuffer::executeCommands                 275       2.1     0.01     0.06
syncFrameState                                           80       2.0     0.03     0.05
prepareTree                                              80       1.8     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 240       1.4     0.01     0.02
importBuffer                                             79       1.2     0.02     0.12
GetPhysicalDeviceSurfaceCapabilities2KHR                240       1.2     0.00     0.02
query                                                  1839       1.1     0.00     0.01
Renderer::flushOutsideRPCommands                         87       1.0     0.01     0.03
CommandQueue::submitCommands                            188       0.9     0.00     0.02
reportMetricsWithPresentTime                             79       0.7     0.01     0.04
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          14       0.7     0.05     0.08
egl::Surface::prepareSwap                               159       0.6     0.00     0.01
