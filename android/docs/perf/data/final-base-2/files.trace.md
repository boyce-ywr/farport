trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      93.4     1.15     2.40
AndroidOwner:measureAndLayout                           169      49.4     0.29     0.59
animation                                                74      42.3     0.57     1.46
compose:lazy:prefetch:execute:urgent                     39      40.8     1.05     1.33
traversal                                                80      27.1     0.34     0.93
compose:lazy:prefetch:compose                            55      27.0     0.49     0.73
draw-VRI[MainActivity]                                   80      26.5     0.33     0.91
input                                                    81      23.5     0.29     0.66
VRI[MainActivity]                                        81      23.4     0.29     0.66
Record View#draw()                                       80      21.4     0.27     0.83
Compose:recompose                                        96      20.1     0.21     0.53
compose:lazy:prefetch:measure                            55      18.9     0.34     0.59
AndroidOwner:onTouch                                     96      18.5     0.19     0.60
AndroidOwner:draw                                        80      18.3     0.23     0.81
TextStringSimpleNode::measure                           108      16.6     0.15     0.39
compose:lazy:prefetch:apply                              55      10.1     0.18     0.28
PausedComposition:applyChanges                           55       9.5     0.17     0.26
AndroidOwner:outOfFrameExecutor                          54       5.9     0.11     0.23
Compose:deactivate                                       56       5.3     0.10     0.22
TextLayout:initLayout                                   108       4.9     0.05     0.12
postAndWait                                              80       4.5     0.06     0.09
Constructing StaticLayout                               108       3.6     0.03     0.08
Compose:recordChanges                                    55       2.9     0.05     0.07
Compose:onForgotten                                      56       2.9     0.05     0.16
Recomposer:recompose                                      3       1.4     0.48     0.60
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.02
Compose:onPositionedCallbacks                            84       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xda40b      1       0.7     0.74     0.74
ViewPostImeInputStage id=0xda40b5e4                       1       0.7     0.69     0.69
deliverInputEvent src=0x# eventTimeNano=# id=0xe3f6b      1       0.6     0.60     0.60
ViewPostImeInputStage id=0xe3f6b28b                       1       0.6     0.58     0.58
deliverInputEvent src=0x# eventTimeNano=# id=0xd57c3      1       0.5     0.52     0.52
Compose:onRemembered                                     55       0.5     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xf2e7b      1       0.5     0.50     0.50
ViewPostImeInputStage id=0xd57c3da4                       1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xf69a0      1       0.5     0.47     0.47
ViewPostImeInputStage id=0xf2e7b11e                       1       0.5     0.47     0.47
compose:lazy:prefetch:resolve-nested                     55       0.5     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xfbc#       1       0.5     0.45     0.45
ViewPostImeInputStage id=0xf69a0b74                       1       0.4     0.45     0.45

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
Drawing  0.00  0.00 #.00 #.00                            81     579.9     7.16     8.61
DrawFrames                                               80     579.1     7.24     8.72
eglSwapBuffersWithDamageKHR                              81     541.8     6.69     8.09
egl::Surface::swapWithDamage                             81     541.3     6.68     8.09
WindowSurfaceVk::swapImpl                                81     541.0     6.68     8.08
WindowSurfaceVk::present                                 81     540.8     6.68     8.08
QueuePresentKHR                                          81     535.7     6.61     8.02
flush commands                                           81      21.6     0.27     0.39
~GraphicBuffer                                           81      15.4     0.19     0.28
freeBuffer                                               81      15.3     0.19     0.28
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.9     0.07     0.16
queueBuffer                                             162       9.4     0.06     0.17
dispatchFrameCallbacks                                   68       8.2     0.12     8.12
prepareAndDraw                                            1       8.1     8.11     8.11
ContextVk::flushAndSubmitCommands                       162       5.4     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.6     0.03     0.08
Renderer::flushRenderPassCommands                       162       3.7     0.02     0.07
FillRectOp                                              708       3.7     0.01     0.04
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.5     0.04     0.07
RenderPassCommandBufferHelper::flushToPrimary           162       3.5     0.02     0.07
AtlasTextOp                                             550       3.3     0.01     0.05
SecondaryCommandBuffer::executeCommands                 244       3.0     0.01     0.06
PathStencilCoverOp                                      162       2.7     0.02     0.05
syncFrameState                                           80       2.7     0.03     0.05
prepareTree                                              81       2.4     0.03     0.05
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     45       1.6     0.04     0.05
CircularRRectOp                                         640       1.5     0.00     0.02
Renderer::flushOutsideRPCommands                         82       1.5     0.02     0.03
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.3     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.01
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
query                                                  1863       1.1     0.00     0.01
DrawAtlasPathOp                                         530       1.1     0.00     0.02
AcquireNextImageKHR                                      81       1.0     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.01     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.03
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CircleOp                                                172       0.6     0.00     0.02
