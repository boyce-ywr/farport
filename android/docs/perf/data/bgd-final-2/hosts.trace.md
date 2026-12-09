trace window: 5382 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      48.1     0.59     1.18
AndroidOwner:measureAndLayout                           125      23.4     0.19     0.35
animation                                                73      18.2     0.25     0.35
traversal                                                81      16.0     0.20     0.62
draw-VRI[MainActivity]                                   81      15.4     0.19     0.61
input                                                    81      13.4     0.17     0.22
VRI[MainActivity]                                        81      13.2     0.16     0.22
compose:lazy:prefetch:compose                            46      11.9     0.26     0.37
Record View#draw()                                       81      10.9     0.13     0.56
compose:lazy:prefetch:execute:urgent                     18      10.8     0.60     0.76
compose:lazy:prefetch:measure                            46      10.6     0.23     0.36
AndroidOwner:draw                                        81       9.8     0.12     0.55
Compose:recompose                                        46       9.6     0.21     0.30
TextStringSimpleNode::measure                           107       9.3     0.09     0.23
AndroidOwner:onTouch                                     96       6.8     0.07     0.26
compose:lazy:prefetch:apply                              46       4.1     0.09     0.15
TextLayout:initLayout                                   104       3.9     0.04     0.09
PausedComposition:applyChanges                           46       3.8     0.08     0.15
postAndWait                                              81       3.8     0.05     0.06
Constructing StaticLayout                               104       3.2     0.03     0.08
AndroidOwner:outOfFrameExecutor                          44       2.7     0.06     0.17
Compose:deactivate                                       46       2.5     0.05     0.16
Compose:onForgotten                                      65       1.1     0.02     0.12
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
Compose:recordChanges                                    46       0.9     0.02     0.04
Compose:onPositionedCallbacks                            79       0.4     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xdc75e      1       0.4     0.39     0.39
Choreographer#onVsync                                    81       0.3     0.00     0.01
ViewPostImeInputStage id=0xdc75e7f5                       1       0.3     0.32     0.32
Compose:onRemembered                                     46       0.2     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xf#b4b      1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xc2bf#      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xd96c#      1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xc96b#      1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xdb#bb      1       0.2     0.17     0.17
ViewPostImeInputStage id=0xf#b4b4                         1       0.2     0.17     0.17
deliverInputEvent src=0x# eventTimeNano=# id=0xf33e2      1       0.2     0.17     0.17
processInputEventForCompatibility                        96       0.2     0.00     0.00
deliverInputEvent src=0x# eventTimeNano=# id=0xe#ac5      1       0.2     0.16     0.16
deliverInputEvent src=0x# eventTimeNano=# id=0xe9b#       1       0.2     0.16     0.16

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     490.7     6.06     9.86
Drawing  0.00  0.00 #.00 #.00                            81     484.1     5.98     9.77
eglSwapBuffersWithDamageKHR                              81     445.5     5.50     6.07
egl::Surface::swapWithDamage                             81     445.0     5.49     6.07
WindowSurfaceVk::swapImpl                                81     444.7     5.49     6.06
WindowSurfaceVk::present                                 81     444.6     5.49     6.06
QueuePresentKHR                                          81     439.8     5.43     5.98
flush commands                                           81      21.6     0.27     0.36
~GraphicBuffer                                           81      15.7     0.19     0.35
freeBuffer                                               81      15.6     0.19     0.35
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.2     0.08     0.14
queueBuffer                                             162       9.3     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.1     0.03     0.09
reportMetricsWithPresentTime                             81       4.7     0.06     3.96
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       3.9     0.02     0.07
FillRectOp                                              784       3.7     0.00     0.05
Renderer::flushRenderPassCommands                       162       3.6     0.02     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.5     0.04     0.06
RenderPassCommandBufferHelper::flushToPrimary           162       3.4     0.02     0.07
AtlasTextOp                                             502       2.9     0.01     0.03
SecondaryCommandBuffer::executeCommands                 245       2.9     0.01     0.06
CircularRRectOp                                        1052       2.9     0.00     0.04
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.4     0.03     0.04
prepareTree                                              81       2.1     0.03     0.04
Renderer::flushOutsideRPCommands                         83       1.5     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.2     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.10
query                                                  1863       1.0     0.00     0.00
AcquireNextImageKHR                                      81       0.9     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.01     0.01
CircleOp                                                174       0.8     0.00     0.02
DrawAtlasPathOp                                         162       0.7     0.00     0.03
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.7     0.01     0.09
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.6     0.00     0.01
CALLBACK_ANIMATION                                       68       0.5     0.01     0.01
unlock                                                   81       0.5     0.01     0.02
