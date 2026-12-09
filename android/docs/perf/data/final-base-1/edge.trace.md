trace window: 5381 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    80     419.9     5.25    67.65
traversal                                                80     349.0     4.36    67.23
draw-VRI[MainActivity]                                   80     348.3     4.35    67.22
postAndWait                                              80     324.9     4.06    67.09
AndroidOwner:measureAndLayout                            99      52.0     0.53     8.13
animation                                                77      47.1     0.61     8.44
compose:lazy:prefetch:compose                            28      27.8     0.99     1.33
compose:lazy:prefetch:execute:urgent                     12      24.0     2.00     2.47
input                                                    81      23.7     0.29     1.17
VRI[MainActivity]                                        81      23.5     0.29     1.16
Record View#draw()                                       81      22.9     0.28     1.92
Compose:recompose                                        28      20.3     0.72     0.95
AndroidOwner:onTouch                                     96      19.0     0.20     0.96
AndroidOwner:draw                                        81      17.9     0.22     1.46
compose:lazy:prefetch:measure                            28      14.7     0.53     0.78
TextStringSimpleNode::measure                            63      11.1     0.18     0.38
compose:lazy:prefetch:apply                              28      10.1     0.36     0.54
PausedComposition:applyChanges                           28       9.7     0.35     0.52
AndroidOwner:outOfFrameExecutor                          27       4.9     0.18     0.40
Compose:deactivate                                       27       4.5     0.17     0.39
Compose:recordChanges                                    28       3.9     0.14     0.18
TextLayout:initLayout                                    62       2.8     0.05     0.10
Compose:onForgotten                                      42       2.3     0.06     0.25
Constructing StaticLayout                                62       1.8     0.03     0.07
Compose:onPositionedCallbacks                            71       1.3     0.02     0.10
deliverInputEvent src=0x# eventTimeNano=# id=0xcd#c0      1       1.1     1.10     1.10
ViewPostImeInputStage id=0xcd#c0c                         1       1.1     1.08     1.08
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xfe6e2      1       0.9     0.86     0.86
ViewPostImeInputStage id=0xfe6e2d0c                       1       0.8     0.81     0.81
Compose:onRemembered                                     28       0.6     0.02     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xf0c41      1       0.6     0.61     0.61
ViewPostImeInputStage id=0xf0c41b5d                       1       0.6     0.59     0.59
deliverInputEvent src=0x# eventTimeNano=# id=0xf#b1       1       0.6     0.58     0.58
ViewPostImeInputStage id=0xf#b1                           1       0.6     0.56     0.56
deliverInputEvent src=0x# eventTimeNano=# id=0xddbc4      1       0.5     0.51     0.51
ViewPostImeInputStage id=0xddbc4e8c                       1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xfc64d      1       0.5     0.47     0.47
deliverInputEvent src=0x# eventTimeNano=# id=0xc#d35      1       0.5     0.47     0.47
ViewPostImeInputStage id=0xfc64d#                         1       0.5     0.45     0.45

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               79    2386.0    30.20   132.92
Acquire Swap Image Before Swap                           80    1671.3    20.89    58.14
AcquireNextImageKHR                                      80    1671.3    20.89    58.14
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     80    1671.0    20.89    58.14
dequeueBuffer                                            80    1670.7    20.88    58.14
Drawing  0.00  0.00 #.00 #.00                            79     767.1     9.71   132.83
eglSwapBuffersWithDamageKHR                              79     715.6     9.06   125.21
egl::Surface::swapWithDamage                             79     715.1     9.05   125.21
WindowSurfaceVk::swapImpl                                79     714.8     9.05   125.20
WindowSurfaceVk::present                                 79     714.6     9.05   125.20
QueuePresentKHR                                          79     710.8     9.00   125.16
flush commands                                           80      35.1     0.44     9.74
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    191      28.4     0.15     9.46
~GraphicBuffer                                           79      15.4     0.19     0.40
freeBuffer                                               79      15.3     0.19     0.40
FillRectOp                                              728       9.8     0.01     6.59
CircleOp                                                112       9.8     0.09     9.28
queueBuffer                                             158       8.6     0.05     0.17
ContextVk::flushAndSubmitCommands                       191       4.3     0.02     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    191       4.2     0.02     0.08
CircularRRectOp                                        1074       3.6     0.00     0.08
Renderer::flushRenderPassCommands                       191       3.3     0.02     0.06
flush layers                                             31       3.1     0.10     0.38
PathStencilCoverOp                                      160       3.1     0.02     0.06
onFrameAvailable - VRI[MainActivity]#0(f:0,a:2)          76       3.0     0.04     0.06
AtlasTextOp                                             506       3.0     0.01     0.10
RenderPassCommandBufferHelper::flushToPrimary           191       2.8     0.01     0.06
SecondaryCommandBuffer::executeCommands                 279       2.3     0.01     0.05
syncFrameState                                           80       2.2     0.03     0.07
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      31       2.2     0.07     0.10
prepareTree                                              80       2.0     0.02     0.06
GetPhysicalDeviceSurfaceCapabilitiesKHR                 240       1.3     0.01     0.01
importBuffer                                             79       1.3     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                240       1.1     0.00     0.01
Renderer::flushOutsideRPCommands                         88       1.1     0.01     0.04
query                                                  1839       1.0     0.00     0.00
CommandQueue::submitCommands                            191       0.9     0.00     0.02
reportMetricsWithPresentTime                             79       0.7     0.01     0.05
shader_compile                                            2       0.7     0.34     0.51
DrawAtlasPathOp                                         160       0.6     0.00     0.02
