trace window: 5389 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     439.0     5.42    69.30
traversal                                                81     366.7     4.53    68.82
draw-VRI[MainActivity]                                   81     366.1     4.52    68.81
postAndWait                                              81     342.3     4.23    68.68
AndroidOwner:measureAndLayout                            99      51.0     0.52     7.89
animation                                                77      46.4     0.60     8.10
compose:lazy:prefetch:compose                            28      27.6     0.99     1.27
input                                                    81      25.4     0.31     0.61
VRI[MainActivity]                                        81      25.2     0.31     0.61
compose:lazy:prefetch:execute:urgent                     12      23.6     1.97     2.52
Record View#draw()                                       81      23.1     0.28     1.89
Compose:recompose                                        28      20.0     0.71     0.96
AndroidOwner:onTouch                                     96      19.7     0.21     0.77
AndroidOwner:draw                                        81      18.0     0.22     1.44
compose:lazy:prefetch:measure                            28      13.9     0.50     0.78
TextStringSimpleNode::measure                            63      10.5     0.17     0.39
compose:lazy:prefetch:apply                              28       9.8     0.35     0.50
PausedComposition:applyChanges                           28       9.5     0.34     0.49
AndroidOwner:outOfFrameExecutor                          27       4.8     0.18     0.42
Compose:deactivate                                       27       4.4     0.16     0.41
Compose:recordChanges                                    28       3.9     0.14     0.21
TextLayout:initLayout                                    62       2.7     0.04     0.11
Compose:onForgotten                                      42       2.3     0.05     0.27
Constructing StaticLayout                                62       1.7     0.03     0.08
Compose:onPositionedCallbacks                            71       1.4     0.02     0.10
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xe7ce#      1       0.9     0.91     0.91
ViewPostImeInputStage id=0xe7ce#                          1       0.9     0.86     0.86
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         2       0.8     0.41     0.47
ViewPostImeInputStage id=0xc#                             2       0.8     0.39     0.44
Compose:onRemembered                                     28       0.6     0.02     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xd#b        1       0.6     0.57     0.57
ViewPostImeInputStage id=0xd#b                            1       0.6     0.56     0.56
deliverInputEvent src=0x# eventTimeNano=# id=0xfb8e8      1       0.5     0.55     0.55
ViewPostImeInputStage id=0xfb8e8e20                       1       0.5     0.53     0.53
deliverInputEvent src=0x# eventTimeNano=# id=0xe#fe2      1       0.5     0.52     0.52
deliverInputEvent src=0x# eventTimeNano=# id=0xf#b75      1       0.5     0.50     0.50
ViewPostImeInputStage id=0xe#fe2                          1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xdbb#       1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xcacf#      1       0.5     0.49     0.49

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80    2445.2    30.57   134.47
Acquire Swap Image Before Swap                           80    1661.8    20.77    58.39
AcquireNextImageKHR                                      80    1661.7    20.77    58.38
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     80    1661.5    20.77    58.38
dequeueBuffer                                            80    1661.1    20.76    58.38
Drawing  0.00  0.00 #.00 #.00                            80     777.9     9.72   134.38
eglSwapBuffersWithDamageKHR                              80     725.4     9.07   126.50
egl::Surface::swapWithDamage                             80     724.9     9.06   126.50
WindowSurfaceVk::swapImpl                                80     724.6     9.06   126.49
WindowSurfaceVk::present                                 80     724.5     9.06   126.49
QueuePresentKHR                                          80     720.7     9.01   126.45
flush commands                                           80      35.4     0.44     9.87
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    191      28.8     0.15     9.66
~GraphicBuffer                                           80      15.6     0.20     0.28
freeBuffer                                               80      15.6     0.19     0.28
FillRectOp                                              724      10.0     0.01     6.83
CircleOp                                                112      10.0     0.09     9.48
queueBuffer                                             160       8.9     0.06     0.16
ContextVk::flushAndSubmitCommands                       191       4.3     0.02     0.08
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    191       4.0     0.02     0.08
CircularRRectOp                                        1074       3.5     0.00     0.10
Renderer::flushRenderPassCommands                       191       3.2     0.02     0.06
flush layers                                             31       3.2     0.10     0.40
onFrameAvailable - VRI[MainActivity]#0(f:0,a:2)          77       3.1     0.04     0.06
AtlasTextOp                                             500       2.9     0.01     0.09
PathStencilCoverOp                                      160       2.9     0.02     0.05
RenderPassCommandBufferHelper::flushToPrimary           191       2.7     0.01     0.05
SecondaryCommandBuffer::executeCommands                 279       2.3     0.01     0.05
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      31       2.2     0.07     0.11
syncFrameState                                           81       2.2     0.03     0.05
prepareTree                                              81       1.9     0.02     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.02
importBuffer                                             80       1.2     0.01     0.02
Renderer::flushOutsideRPCommands                         88       1.1     0.01     0.05
query                                                  1862       1.0     0.00     0.00
CommandQueue::submitCommands                            191       0.9     0.00     0.03
shader_compile                                            2       0.8     0.38     0.58
reportMetricsWithPresentTime                             80       0.7     0.01     0.05
DrawAtlasPathOp                                         160       0.6     0.00     0.02
