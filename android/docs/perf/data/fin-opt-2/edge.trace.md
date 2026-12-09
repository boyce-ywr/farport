trace window: 5382 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    80     450.4     5.63   106.75
traversal                                                80     385.5     4.82   106.34
draw-VRI[MainActivity]                                   80     384.9     4.81   106.34
postAndWait                                              80     365.1     4.56   106.21
AndroidOwner:measureAndLayout                            81      44.8     0.55     0.91
animation                                                78      41.8     0.54     1.11
compose:lazy:prefetch:compose                            28      27.5     0.98     2.38
input                                                    81      23.0     0.28     0.80
VRI[MainActivity]                                        81      22.8     0.28     0.80
compose:lazy:prefetch:execute:urgent                     11      21.0     1.91     2.47
Compose:recompose                                        28      19.9     0.71     2.03
Record View#draw()                                       81      19.3     0.24     1.45
AndroidOwner:onTouch                                     96      18.3     0.19     0.63
compose:lazy:prefetch:apply                              28      17.0     0.61     7.49
AndroidOwner:draw                                        81      17.0     0.21     1.43
PausedComposition:applyChanges                           28      16.7     0.60     7.47
compose:lazy:prefetch:measure                            28      14.8     0.53     0.84
TextStringSimpleNode::measure                            63      11.1     0.18     0.45
AndroidOwner:outOfFrameExecutor                          27       4.2     0.16     0.45
Compose:recordChanges                                    28       4.1     0.14     0.20
Compose:deactivate                                       27       3.8     0.14     0.44
TextLayout:initLayout                                    62       2.8     0.04     0.15
Compose:onForgotten                                      42       2.1     0.05     0.36
Constructing StaticLayout                                62       1.9     0.03     0.11
Compose:onPositionedCallbacks                            53       1.2     0.02     0.08
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xc#cf8      1       0.8     0.76     0.76
ViewPostImeInputStage id=0xc#cf8                          1       0.7     0.74     0.74
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c3       1       0.7     0.72     0.72
ViewPostImeInputStage id=0xc#c3                           1       0.7     0.68     0.68
deliverInputEvent src=0x# eventTimeNano=# id=0xeacce      1       0.5     0.51     0.51
deliverInputEvent src=0x# eventTimeNano=# id=0xd8a19      1       0.5     0.51     0.51
ViewPostImeInputStage id=0xeacce#                         1       0.5     0.49     0.49
ViewPostImeInputStage id=0xd8a19b52                       1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xc#ad9      1       0.5     0.47     0.47
deliverInputEvent src=0x# eventTimeNano=# id=0xd6f#d      1       0.5     0.47     0.47
deliverInputEvent src=0x# eventTimeNano=# id=0xfc53d      1       0.5     0.46     0.46
ViewPostImeInputStage id=0xd6f#da                         1       0.5     0.45     0.45
ViewPostImeInputStage id=0xc#ad9f                         1       0.4     0.44     0.44
ViewPostImeInputStage id=0xfc53ddd7                       1       0.4     0.44     0.44

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               79    2381.5    30.15   172.05
Acquire Swap Image Before Swap                           80    1627.2    20.34    58.06
AcquireNextImageKHR                                      80    1627.1    20.34    58.06
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     80    1626.8    20.34    58.06
dequeueBuffer                                            80    1626.5    20.33    58.05
Drawing  0.00  0.00 #.00 #.00                            79     806.4    10.21   171.96
eglSwapBuffersWithDamageKHR                              79     751.4     9.51   164.12
egl::Surface::swapWithDamage                             79     750.9     9.51   164.11
WindowSurfaceVk::swapImpl                                79     750.6     9.50   164.11
WindowSurfaceVk::present                                 79     750.5     9.50   164.11
QueuePresentKHR                                          79     746.8     9.45   164.05
flush commands                                           80      34.3     0.43     9.41
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    191      27.9     0.15     9.20
~GraphicBuffer                                           79      14.6     0.19     0.29
freeBuffer                                               79      14.6     0.18     0.28
FillRectOp                                              722       9.7     0.01     6.68
CircleOp                                                 84       9.7     0.12     9.07
queueBuffer                                             158       9.1     0.06     0.16
reportMetricsWithPresentTime                             79       4.9     0.06     4.18
ContextVk::flushAndSubmitCommands                       191       4.1     0.02     0.08
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    191       4.1     0.02     0.08
CircularRRectOp                                        1076       3.4     0.00     0.10
flush layers                                             31       3.3     0.11     0.51
Renderer::flushRenderPassCommands                       191       3.2     0.02     0.06
AtlasTextOp                                             502       2.9     0.01     0.10
PathStencilCoverOp                                      160       2.9     0.02     0.05
onFrameAvailable - VRI[MainActivity]#0(f:0,a:2)          65       2.8     0.04     0.06
RenderPassCommandBufferHelper::flushToPrimary           191       2.6     0.01     0.06
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      31       2.4     0.08     0.13
SecondaryCommandBuffer::executeCommands                 280       2.2     0.01     0.05
syncFrameState                                           80       2.0     0.03     0.05
prepareTree                                              80       1.8     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 240       1.4     0.01     0.02
importBuffer                                             80       1.2     0.02     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                240       1.2     0.00     0.02
Renderer::flushOutsideRPCommands                         89       1.1     0.01     0.04
query                                                  1839       1.0     0.00     0.00
CommandQueue::submitCommands                            191       0.9     0.00     0.01
egl::Surface::prepareSwap                               160       0.6     0.00     0.02
DrawAtlasPathOp                                         160       0.6     0.00     0.02
